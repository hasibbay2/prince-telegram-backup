package com.prince.tgbackup

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** In-memory face-crop cache so grid cells don't reload on scroll. */
private val faceCropCache = android.util.LruCache<Long, Bitmap>(120)

/** Circular crop of one face from its photo (loaded + cropped on device). */
@Composable
fun FaceCropImage(
    face: Face,
    media: MediaItem?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember(face.id, media?.id) {
        mutableStateOf<Bitmap?>(faceCropCache.get(face.id))
    }
    LaunchedEffect(face.id, media?.id) {
        if (bitmap != null) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) {
            if (media == null) {
                null
            } else {
                runCatching {
                    // Local photo via the same reliable routes the scanner
                    // uses (MediaStore-id URI + loadThumbnail; the stored
                    // URI alone failed for every cover in v0.4.2, leaving
                    // placeholder icons), or the Telegram thumbnail for
                    // cloud-only items.
                    val full = if (!media.localDeleted) {
                        runCatching {
                            FaceEngine.loadBitmapForItem(context, media, 640)
                        }.getOrNull()
                    } else {
                        CloudSync.thumbnail(context, media)?.let { file ->
                            android.graphics.BitmapFactory.decodeFile(file.absolutePath)
                        }
                    } ?: return@runCatching null
                    val marginX = (face.right - face.left) * 0.35f
                    val marginY = (face.bottom - face.top) * 0.35f
                    val left = ((face.left - marginX) * full.width).toInt()
                        .coerceIn(0, full.width - 1)
                    val top = ((face.top - marginY) * full.height).toInt()
                        .coerceIn(0, full.height - 1)
                    val right = ((face.right + marginX) * full.width).toInt()
                        .coerceIn(left + 1, full.width)
                    val bottom = ((face.bottom + marginY) * full.height).toInt()
                        .coerceIn(top + 1, full.height)
                    val side = minOf(right - left, bottom - top)
                    val cx = (left + right) / 2
                    val cy = (top + bottom) / 2
                    val x = (cx - side / 2).coerceIn(0, full.width - side)
                    val y = (cy - side / 2).coerceIn(0, full.height - side)
                    Bitmap.createBitmap(full, x, y, side, side)
                        .also { faceCropCache.put(face.id, it) }
                }.getOrNull()
            }
        }
    }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text("👤", fontSize = 22.sp)
        }
    }
}

/**
 * People screen: enable the face engine, watch scan progress, browse
 * person groups, name/merge/hide people. All face data stays on the phone.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PeopleScreen(
    items: List<MediaItem>,
    onOpenPerson: (Person) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    val faceDao = remember { AppDb.get(context).faceDao() }
    val persons by faceDao.observePersons().collectAsState(initial = emptyList())
    val stats by faceDao.observePersonStats().collectAsState(initial = emptyList())
    val faces by faceDao.observeFaces().collectAsState(initial = emptyList())
    val scannedCount by faceDao.observeScannedCount()
        .collectAsState(initial = 0)
    val progress by FaceEngine.progress.collectAsState()
    var enabled by remember { mutableStateOf(prefs.faceEnabled) }
    var detectorReady by remember { mutableStateOf<Boolean?>(null) }
    var diagTick by remember { mutableStateOf(0) }
    LaunchedEffect(enabled, progress.running) {
        if (enabled) {
            // Opening People with the engine on resumes any pending scan
            // (also triggers the v0.4 self-heal on first v0.4.1 run).
            if (!progress.running) FaceScheduler.enqueueNow(context)
            detectorReady = withContext(Dispatchers.IO) {
                FaceEngine.detectorModuleAvailable(context)
            }
            diagTick++
        }
    }

    var showHidden by remember { mutableStateOf(false) }
    var showSingletons by remember { mutableStateOf(false) }
    var menuTarget by remember { mutableStateOf<Person?>(null) }
    var threshold by remember { mutableStateOf(prefs.faceThreshold) }
    var suggestions by remember {
        mutableStateOf<List<FaceEngine.MergeSuggestion>>(emptyList())
    }
    LaunchedEffect(persons.size, faces.size, progress.running) {
        if (!progress.running && faces.isNotEmpty()) {
            suggestions = withContext(Dispatchers.IO) {
                FaceEngine.mergeSuggestions(context)
            }
        }
    }
    var splitTarget by remember { mutableStateOf<Person?>(null) }
    var splitSelection by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var renameTarget by remember { mutableStateOf<Person?>(null) }
    var renameText by remember { mutableStateOf("") }
    var mergeSelection by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var confirmMerge by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val statByPerson = remember(stats) { stats.associateBy { it.personId } }
    val faceById = remember(faces) { faces.associateBy { it.id } }
    val mediaById = remember(items) { items.associateBy { it.id } }
    val visiblePersons = persons
        .filter { showHidden || !it.hidden }
        .filter { (statByPerson[it.id]?.photoCount ?: 0) > 0 }
        .sortedByDescending { statByPerson[it.id]?.photoCount ?: 0 }

    val eligiblePhotos = remember(items) {
        items.count {
            it.type == MediaType.IMAGE && !it.localDeleted &&
                !(prefs.faceSkipScreenshots &&
                    it.folder.contains("screenshot", ignoreCase = true))
        }
    }

    fun coverFace(person: Person): Face? =
        faceById[person.coverFaceId]
            ?: faces.firstOrNull { it.personId == person.id }

    Column(modifier = Modifier.fillMaxSize()) {
        Text("মানুষ", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "ফেস ইঞ্জিন ফোনেই মুখ চিনে একই মানুষের ছবি একসঙ্গে সাজায়। " +
                "মুখের ডেটা টেলিগ্রামে যায় না — শুধু ইনডেক্স ব্যাকআপে, তোমার " +
                "ব্যাকআপ পাসওয়ার্ডে এনক্রিপ্ট হয়ে থাকতে পারে।",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))

        if (!enabled) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("ফেস ইঞ্জিন বন্ধ আছে", fontWeight = FontWeight.Bold)
                    Text(
                        "ফেস মডেল অ্যাপের ভেতরেই আছে। চালু করলে ছবিগুলো ফোনেই " +
                            "স্ক্যান হবে; শুধু মুখ চেনার অংশটা প্রথমবার Google Play " +
                            "Services থেকে নামতে পারে (ইন্টারনেট চালু রাখো)। " +
                            "প্রথম স্ক্যানে সময় লাগতে পারে — চার্জে লাগিয়ে রাখলে ভালো।",
                        fontSize = 13.sp
                    )
                    Button(
                        onClick = {
                            prefs.faceEnabled = true
                            enabled = true
                            FaceScheduler.enqueueNow(context)
                            FaceScheduler.schedulePeriodic(context)
                            status = "ফেস ইঞ্জিন চালু হয়েছে, স্ক্যান শুরু হচ্ছে…"
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("ফেস ইঞ্জিন চালু করো") }
                }
            }
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val total = progress.total
                    val scanned = progress.scanned
                    Text(
                        when {
                            progress.running && total > 0 ->
                                "স্ক্যান হচ্ছে: ${bn(scanned)}/${bn(total)}টি ছবি" +
                                    if (progress.facesFound > 0)
                                        " · ${bn(progress.facesFound)}টি মুখ পাওয়া গেছে" else ""
                            progress.message != null -> progress.message!!
                            else -> "ফেস ইঞ্জিন চালু আছে"
                        },
                        fontWeight = FontWeight.Bold, fontSize = 14.sp
                    )
                    if (progress.running && total > 0) {
                        LinearProgressIndicator(
                            progress = { scanned.toFloat() / total.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (progress.running) {
                            OutlinedButton(onClick = { FaceScheduler.pause(context) }) {
                                Text("থামাও")
                            }
                        } else {
                            OutlinedButton(
                                onClick = { FaceScheduler.enqueueNow(context) }
                            ) { Text("এখন স্ক্যান করো") }
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        FaceEngine.recluster(context)
                                    }
                                    busy = false
                                    status = "আবার গ্রুপ করা হয়ে গেছে"
                                }
                            }
                        ) { Text("আবার গ্রুপ করো") }
                    }
                    if (!MediaScanner.hasImagePermission(context)) {
                        Text(
                            "⚠ ছবির পারমিশন দেওয়া নেই — ফেস স্ক্যান চলবে না। " +
                                "ফোনের সেটিংস থেকে অ্যাপটাকে ছবির অনুমতি " +
                                "(সব ছবি) দাও।",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    // Real counts + diagnostics: if something is broken, a
                    // screenshot of this card shows exactly where.
                    val groupCount = visiblePersons.size
                    Text(
                        "মোট ছবি ${bn(eligiblePhotos)}টি · স্ক্যান হয়েছে " +
                            "${bn(scannedCount)}টি · মুখ ${bn(faces.size)}টি · " +
                            "গ্রুপ ${bn(groupCount)}টি",
                        fontSize = 13.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Merge suggestions: groups just below the threshold.
        if (enabled && suggestions.isNotEmpty() && !progress.running) {
            Spacer(Modifier.height(10.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "একই মানুষ হতে পারে — এক করবে?",
                        fontWeight = FontWeight.Bold, fontSize = 14.sp
                    )
                    for (sug in suggestions) {
                        val pa = persons.firstOrNull { it.id == sug.personA }
                        val pb = persons.firstOrNull { it.id == sug.personB }
                        if (pa == null || pb == null) continue
                        val fa = coverFace(pa)
                        val fb = coverFace(pb)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (fa != null) FaceCropImage(
                                fa, mediaById[fa.mediaId],
                                Modifier.size(48.dp)
                            )
                            Text(
                                "${bn(statByPerson[pa.id]?.photoCount ?: 0)}টি",
                                fontSize = 12.sp
                            )
                            Text(
                                "＋ ${bn((sug.score * 100).toInt())}%",
                                fontSize = 13.sp
                            )
                            if (fb != null) FaceCropImage(
                                fb, mediaById[fb.mediaId],
                                Modifier.size(48.dp)
                            )
                            Text(
                                "${bn(statByPerson[pb.id]?.photoCount ?: 0)}টি",
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                val keep = if (
                                    (statByPerson[pa.id]?.photoCount ?: 0) >=
                                    (statByPerson[pb.id]?.photoCount ?: 0)
                                ) pa else pb
                                val other = if (keep == pa) pb else pa
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        faceDao.moveFaces(other.id, keep.id)
                                        if (keep.name.isNullOrBlank() &&
                                            !other.name.isNullOrBlank()
                                        ) {
                                            faceDao.updatePerson(
                                                keep.copy(name = other.name)
                                            )
                                        }
                                        faceDao.deletePerson(other.id)
                                    }
                                    suggestions = suggestions - sug
                                    status = "মার্জ হয়ে গেছে"
                                    IndexBackupScheduler.enqueueNow(context)
                                }
                            }) { Text("এক করো") }
                            TextButton(onClick = {
                                prefs.faceMergeDismissed =
                                    prefs.faceMergeDismissed +
                                        "${minOf(sug.personA, sug.personB)}:" +
                                        "${maxOf(sug.personA, sug.personB)}"
                                suggestions = suggestions - sug
                            }) { Text("না") }
                        }
                    }
                }
            }
        }

        status?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (mergeSelection.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "${bn(mergeSelection.size)}জন বাছাই করা হয়েছে",
                        modifier = Modifier.weight(1f),
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(onClick = { mergeSelection = emptySet() }) {
                        Text("বাতিল")
                    }
                    Button(
                        enabled = mergeSelection.size >= 2,
                        onClick = { confirmMerge = true }
                    ) { Text("একজন করো (মার্জ)") }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        if (enabled && visiblePersons.isEmpty() && !progress.running) {
            Text(
                "এখনো কোনো মানুষের গ্রুপ তৈরি হয়নি। স্ক্যান শেষ হলে এখানে " +
                    "মানুষ অনুযায়ী ছবি সাজানো থাকবে।",
                fontSize = 14.sp
            )
        }
        if (persons.any { it.hidden }) {
            TextButton(onClick = { showHidden = !showHidden }) {
                Text(if (showHidden) "লুকানো মানুষ লুকাও" else "লুকানো মানুষ দেখাও")
            }
        }

        val multiPersons = visiblePersons.filter {
            (statByPerson[it.id]?.photoCount ?: 0) >= 2 ||
                !it.name.isNullOrBlank()
        }
        val singletonPersons = visiblePersons - multiPersons.toSet()
        if (singletonPersons.isNotEmpty()) {
            TextButton(onClick = { showSingletons = !showSingletons }) {
                Text(
                    if (showSingletons) {
                        "একটি করে ছবির গ্রুপ লুকাও"
                    } else {
                        "আরও ${bn(singletonPersons.size)}টি গ্রুপ " +
                            "(একটি করে ছবি) দেখাও"
                    }
                )
            }
        }
        val gridPersons = if (showSingletons || multiPersons.isEmpty()) {
            visiblePersons
        } else {
            multiPersons
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(gridPersons, key = { it.id }) { person ->
                val stat = statByPerson[person.id]
                val selected = person.id in mergeSelection
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            if (mergeSelection.isNotEmpty()) {
                                mergeSelection = if (selected) {
                                    mergeSelection - person.id
                                } else {
                                    mergeSelection + person.id
                                }
                            } else {
                                onOpenPerson(person)
                            }
                        },
                        onLongClick = {
                            if (mergeSelection.isNotEmpty()) {
                                mergeSelection = mergeSelection + person.id
                            } else {
                                menuTarget = person
                            }
                        }
                    )
                ) {
                    val cover = coverFace(person)
                    Box {
                        if (cover != null) {
                            FaceCropImage(
                                face = cover,
                                media = mediaById[cover.mediaId],
                                modifier = Modifier
                                    .size(72.dp)
                                    .then(
                                        if (selected) Modifier.border(
                                            3.dp,
                                            MaterialTheme.colorScheme.primary,
                                            CircleShape
                                        ) else Modifier
                                    )
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant
                                    ),
                                contentAlignment = Alignment.Center
                            ) { Text("👤", fontSize = 28.sp) }
                        }
                        if (selected) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("✓", color = Color.White, fontSize = 14.sp)
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        person.name?.takeIf { it.isNotBlank() } ?: "নাম দাও",
                        fontSize = 13.sp,
                        fontWeight = if (person.name.isNullOrBlank()) {
                            FontWeight.Normal
                        } else FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        "${bn(stat?.photoCount ?: 0)}টি ছবি" +
                            if (person.hidden) " · লুকানো" else "",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    splitTarget?.let { person ->
        val personFaces = faces.filter { it.personId == person.id && !it.excluded }
        AlertDialog(
            onDismissRequest = { splitTarget = null },
            title = { Text("ভুল ছবিগুলো বাছো") },
            text = {
                Column {
                    Text(
                        "যে ছবিগুলো এই মানুষের নয় সেগুলোতে চাপ দাও, " +
                            "তারপর আলাদা করো। আলাদা করা ছবি আর এই " +
                            "গ্রুপের সঙ্গে মিশবে না।",
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.height(360.dp)
                    ) {
                        items(personFaces, key = { it.id }) { face ->
                            val chosen = face.id in splitSelection
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .combinedClickable(onClick = {
                                        splitSelection = if (chosen) {
                                            splitSelection - face.id
                                        } else {
                                            splitSelection + face.id
                                        }
                                    })
                                    .then(
                                        if (chosen) Modifier.border(
                                            3.dp,
                                            MaterialTheme.colorScheme.error,
                                            CircleShape
                                        ) else Modifier
                                    )
                            ) {
                                FaceCropImage(
                                    face, mediaById[face.mediaId],
                                    Modifier.fillMaxSize()
                                )
                                if (chosen) {
                                    Text(
                                        "✕", color = Color.Red,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.align(Alignment.TopEnd)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = splitSelection.isNotEmpty() &&
                        splitSelection.size < personFaces.size,
                    onClick = {
                        val chosen = splitSelection
                        val remaining = personFaces
                            .filter { it.id !in chosen }
                        splitTarget = null
                        busy = true
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val newId = faceDao.insertPerson(
                                    Person(
                                        coverFaceId = chosen.first(),
                                        createdAt = System.currentTimeMillis()
                                    )
                                )
                                for (face in personFaces) {
                                    if (face.id in chosen) {
                                        faceDao.updateFace(
                                            face.copy(personId = newId)
                                        )
                                    }
                                }
                                val pairs = prefs.faceCannotLink.toMutableSet()
                                for (a in chosen) for (b in remaining) {
                                    pairs += "${minOf(a, b.id)}:${maxOf(a, b.id)}"
                                }
                                prefs.faceCannotLink = pairs
                            }
                            busy = false
                            status = "আলাদা গ্রুপ হয়ে গেছে — এবার নাম দাও"
                            IndexBackupScheduler.enqueueNow(context)
                        }
                    }
                ) { Text("আলাদা করো (${bn(splitSelection.size)}টি)") }
            },
            dismissButton = {
                TextButton(onClick = { splitTarget = null }) {
                    Text("বাতিল")
                }
            }
        )
    }

    menuTarget?.let { person ->
        AlertDialog(
            onDismissRequest = { menuTarget = null },
            title = {
                Text(person.name?.takeIf { it.isNotBlank() } ?: "নাম দেওয়া হয়নি")
            },
            text = {
                Column {
                    TextButton(onClick = {
                        menuTarget = null
                        renameTarget = person
                        renameText = person.name ?: ""
                    }) { Text("নাম দাও / বদলাও") }
                    TextButton(onClick = {
                        menuTarget = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                faceDao.updatePerson(
                                    person.copy(hidden = !person.hidden)
                                )
                            }
                        }
                    }) { Text(if (person.hidden) "দেখাও" else "লুকাও") }
                    TextButton(onClick = {
                        menuTarget = null
                        splitTarget = person
                        splitSelection = emptySet()
                    }) { Text("ভুল ছবি আলাদা করো") }
                    TextButton(onClick = {
                        menuTarget = null
                        mergeSelection = mergeSelection + person.id
                        status = "আরেকজনকে চেপে ধরে বেছে মার্জ করো"
                    }) { Text("মার্জের জন্য বাছো") }
                }
            },
            confirmButton = {
                TextButton(onClick = { menuTarget = null }) { Text("বন্ধ করো") }
            }
        )
    }

    renameTarget?.let { person ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("নাম দাও") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("মানুষের নাম") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = renameText.trim()
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            faceDao.updatePerson(
                                person.copy(name = name.ifBlank { null })
                            )
                        }
                        IndexBackupScheduler.enqueueNow(context)
                    }
                    renameTarget = null
                }) { Text("সেভ করো") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("বাতিল") }
            }
        )
    }

    if (confirmMerge) {
        val targets = persons.filter { it.id in mergeSelection }
        val keep = targets.maxByOrNull { statByPerson[it.id]?.photoCount ?: 0 }
        AlertDialog(
            onDismissRequest = { confirmMerge = false },
            title = { Text("একজন মানুষ করবে?") },
            text = {
                Text(
                    "${bn(targets.size)}টা গ্রুপ মিলিয়ে একজন করা হবে" +
                        (keep?.name?.let { " (নাম থাকবে: $it)" } ?: "") +
                        "। ছবি মুছবে না, শুধু গ্রুপ এক হবে।"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmMerge = false
                    if (keep != null) {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                targets.filter { it.id != keep.id }.forEach { other ->
                                    faceDao.moveFaces(other.id, keep.id)
                                    if (keep.name.isNullOrBlank() &&
                                        !other.name.isNullOrBlank()
                                    ) {
                                        faceDao.updatePerson(
                                            keep.copy(name = other.name)
                                        )
                                    }
                                    faceDao.deletePerson(other.id)
                                }
                            }
                            mergeSelection = emptySet()
                            status = "মার্জ হয়ে গেছে"
                            IndexBackupScheduler.enqueueNow(context)
                        }
                    }
                }) { Text("মার্জ করো") }
            },
            dismissButton = {
                TextButton(onClick = { confirmMerge = false }) { Text("বাতিল") }
            }
        )
    }
}
