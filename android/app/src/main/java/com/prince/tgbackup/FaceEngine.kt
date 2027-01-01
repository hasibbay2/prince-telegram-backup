package com.prince.tgbackup

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * On-device face engine (v0.4).
 *
 * Detection: ML Kit Face Detection, unbundled variant — the model is
 * downloaded and updated by Google Play Services, so the APK only grows
 * ~0.8 MB. Landmarks (eyes/nose/mouth) are used for alignment.
 *
 * Embedding: Intel OpenVINO `face-reidentification-retail-0095`
 * (MobileNetV2-SE + PReLU, LFW 0.9947), Apache-2.0 weights, converted to
 * TensorFlow Lite by the face_detection_tflite project (Apache-2.0).
 * Input [1,128,128,3] float RGB normalized to [-1,1], output [1,256].
 * The 4.5 MB model is BUNDLED in assets (v0.4.1): v0.4 downloaded it on
 * first enable and that download could hang with no progress (the pinned
 * raw.githubusercontent URL serves chunked, no Content-Length, so the
 * percent never moved), leaving the engine unusable. Reliability beats
 * the ~4 MB size saving. The download path remains only as a fallback if
 * the bundled asset is somehow missing.
 *
 * Alignment: similarity transform mapping the five landmarks to Intel's
 * published reference points for this model.
 *
 * Clustering: cosine similarity against person centroids, default
 * threshold 0.42 (user-adjustable). Calibrated offline on LFW-funneled
 * (12 people x 25 photos, this exact model): same-person cosine median
 * ~0.55-0.64, different-person p99 ~0.32-0.37; greedy centroid
 * clustering at 0.40-0.45 gave 12-18 clusters for 12 people at 100%
 * purity, while 0.55 split people into 44 clusters. The conversion's
 * published verification point (~0.52) is for 1:1 matching, too strict
 * for grouping a personal library.
 *
 * Privacy: embeddings and groups live only in the phone's Room database.
 * They are never uploaded to Telegram except inside the index backup,
 * encrypted with the user's backup password (see IndexBackup.kt).
 */
object FaceEngine {
    private const val TAG = "FaceEngine"

    const val MODEL_URL =
        "https://raw.githubusercontent.com/hugocornellier/face_detection_tflite/" +
            "4a533e273fcced0d9c0b2f272655b15d9e994d0a/assets/models/intel0095_float32.tflite"
    const val MODEL_SHA256 =
        "0dd1addf3b165e61b1f1a1a957eeeaf1b9ce0c33472d48faa52b92a4fc9a83a0"
    const val MODEL_SIZE_MB = "৪.৫"
    const val INPUT_SIZE = 128
    const val EMBEDDING_DIM = 256
    const val MATCH_THRESHOLD = 0.50f

    // Intel's published reference landmarks (normalized) for this model,
    // IMAGE-relative order: image-left eye, image-right eye, nose tip,
    // image-left lip corner, image-right lip corner.
    // Plain floats (not PointF) so the object can load in JVM unit tests.
    private val REFERENCE_XY = floatArrayOf(
        0.31556875f, 0.46157411f,
        0.68262292f, 0.46157411f,
        0.50026250f, 0.64050536f,
        0.34947188f, 0.82469196f,
        0.65343646f, 0.82469196f
    )

    /**
     * Bump when scan semantics change; triggers self-heal of old state.
     * v3 (v0.4.3): landmark left/right were swapped (see detect()), so all
     * embeddings computed before are garbage and face-bearing photos are
     * re-embedded. Zero-face photos keep their scanned mark.
     * v5 (v0.4.5): same person still split into separate groups on
     * v0.4.4 at every slider value, so force one clean re-embed of all
     * face-bearing photos (stale embeddings from an earlier build with
     * the same scan version would otherwise survive forever) and reset
     * the match threshold to the model publisher's same-person point
     * (0.34; the old 0.42 default was stricter than the upstream
     * false-accept 1e-3 threshold for this exact model).
     * v6 (v0.4.6): alignment now follows the model publisher's exact
     * two-step warp (similarity to the ArcFace 112 template, then the
     * anisotropic K mapping to Intel's 96x112 template scaled to 128).
     * The old single similarity fit directly to the final reference
     * points cannot match both axes at once, so every crop was
     * distorted differently from what the model was calibrated on.
     * v7 (v0.4.8): the v0.4.7 self-test proved embeddings on the
     * phone were NaN (same crop scored 0%, nearest -100%), so every
     * face became its own group. All stored embeddings are garbage
     * and must be recomputed with the fixed Embedder.
     */
    const val SCAN_VERSION = 7

    data class ScanProgress(
        val running: Boolean = false,
        val scanned: Int = 0,
        val total: Int = 0,
        val facesFound: Int = 0,
        val errors: Int = 0,
        val message: String? = null
    )

    private val _progress = MutableStateFlow(ScanProgress())
    val progress: StateFlow<ScanProgress> = _progress

    fun setProgress(p: ScanProgress) {
        _progress.value = p
    }

    // ---------------------------------------------------------- model file

    const val MODEL_ASSET = "models/intel0095_float32.tflite"

    fun modelFile(context: Context): File =
        File(File(context.filesDir, "models").apply { mkdirs() }, "intel0095_float32.tflite")

    /** True when the embedding model ships inside the APK (v0.4.1+). */
    fun isModelBundled(context: Context): Boolean = runCatching {
        context.assets.open(MODEL_ASSET).use { it.read() >= 0 }
    }.getOrDefault(false)

    fun isModelReady(context: Context): Boolean {
        if (isModelBundled(context)) return true
        val f = modelFile(context)
        return f.exists() && f.length() > 1_000_000 &&
            sha256(f) == MODEL_SHA256
    }

    /** Model bytes: bundled asset first, downloaded file as fallback. */
    fun modelBytes(context: Context): ByteArray {
        runCatching {
            return context.assets.open(MODEL_ASSET).use { it.readBytes() }
        }
        val f = modelFile(context)
        check(f.exists()) { "ফেস মডেল পাওয়া যাচ্ছে না" }
        return f.readBytes()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Downloads the embedding model once (4.5 MB) and verifies its hash. */
    suspend fun downloadModel(
        context: Context,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        val target = modelFile(context)
        if (isModelReady(context)) return@withContext target
        val tmp = File(target.parentFile, target.name + ".part")
        val conn = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "PrinceBackup/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("মডেল ডাউনলোড ব্যর্থ (সার্ভার ${conn.responseCode})")
            }
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        done += read
                        onProgress(done, total)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (sha256(tmp) != MODEL_SHA256) {
            tmp.delete()
            throw IllegalStateException("মডেল ফাইলটা ঠিকমতো নামেনি (হ্যাশ মিলছে না), আবার চেষ্টা করো")
        }
        if (target.exists()) target.delete()
        check(tmp.renameTo(target)) { "মডেল সেভ করা যায়নি" }
        target
    }

    // ---------------------------------------------------------- embedding

    class Embedder(context: Context) : AutoCloseable {
        private val modelBuffer: ByteBuffer
        private var interpreter: Interpreter
        private var configIndex = 0

        // Interpreter configurations tried in order. The v0.4.7
        // self-test showed the model returning NaN on the phone with
        // the old config (4 threads, default delegate), which made
        // every embedding NaN and every face its own group. XNNPACK
        // off + single thread first; fall through if output is still
        // non-finite.
        private val configs: List<() -> Interpreter.Options> = listOf(
            { Interpreter.Options().setNumThreads(1).setUseXNNPACK(false) },
            { Interpreter.Options().setNumThreads(4).setUseXNNPACK(false) },
            { Interpreter.Options().setNumThreads(1) },
            { Interpreter.Options().setNumThreads(4) }
        )

        init {
            val bytes = modelBytes(context)
            modelBuffer = ByteBuffer.allocateDirect(bytes.size)
                .order(ByteOrder.nativeOrder())
                .put(bytes)
                .apply { rewind() }
            interpreter = newInterpreter()
            val inShape = interpreter.getInputTensor(0).shape()
            val outShape = interpreter.getOutputTensor(0).shape()
            check(
                inShape.contentEquals(intArrayOf(1, INPUT_SIZE, INPUT_SIZE, 3)) &&
                    outShape.contentEquals(intArrayOf(1, EMBEDDING_DIM))
            ) {
                "মডেলের আকার মিলছে না: in=${inShape.toList()} out=${outShape.toList()}"
            }
        }

        private fun newInterpreter(): Interpreter {
            modelBuffer.rewind()
            return Interpreter(modelBuffer, configs[configIndex]())
        }

        /** [face] must be a 128x128 aligned crop. Returns L2-normalized embedding. */
        fun embed(face: Bitmap): FloatArray {
            val scaled = if (face.width == INPUT_SIZE && face.height == INPUT_SIZE) face
            else Bitmap.createScaledBitmap(face, INPUT_SIZE, INPUT_SIZE, true)
            val input = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * 4)
                .order(ByteOrder.nativeOrder())
            val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
            scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
            for (px in pixels) {
                // RGB, normalized to [-1, 1] as the conversion specifies.
                input.putFloat((((px shr 16) and 0xFF) - 127.5f) / 127.5f)
                input.putFloat((((px shr 8) and 0xFF) - 127.5f) / 127.5f)
                input.putFloat(((px and 0xFF) - 127.5f) / 127.5f)
            }
            while (true) {
                input.rewind()
                val output = Array(1) { FloatArray(EMBEDDING_DIM) }
                interpreter.run(input, output)
                val emb = output[0]
                if (emb.all { it.isFinite() } && emb.any { it != 0f }) {
                    return l2Normalize(emb)
                }
                // Non-finite/zero output: this delegate config is
                // broken on this phone. Try the next one; never store
                // a garbage embedding.
                Log.w(
                    TAG,
                    "embedder config $configIndex gave non-finite output"
                )
                if (configIndex >= configs.lastIndex) {
                    error("ফেস মডেল এই ফোনে হিসাব দিচ্ছে না (NaN)")
                }
                configIndex++
                interpreter.close()
                interpreter = newInterpreter()
            }
        }

        override fun close() = interpreter.close()
    }

    fun l2Normalize(v: FloatArray): FloatArray {
        var sum = 0.0
        for (x in v) sum += x * x
        val norm = sqrt(sum).toFloat()
        if (!norm.isFinite() || norm <= 0f) return v
        return FloatArray(v.size) { v[it] / norm }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        val n = min(a.size, b.size)
        for (i in 0 until n) dot += a[i] * b[i]
        return dot
    }

    fun embeddingToBytes(v: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { buffer.putFloat(it) }
        return buffer.array()
    }

    fun bytesToEmbedding(bytes: ByteArray): FloatArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.getFloat(it * 4) }
    }

    // ---------------------------------------------------------- image load

    /** Decodes a photo downscaled to at most [maxDim], EXIF rotation applied. */
    fun loadUprightBitmap(context: Context, uri: Uri, maxDim: Int = 1280): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null

        val rotation = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                when (ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)
        if (rotation != 0f) {
            val matrix = Matrix().apply { postRotate(rotation) }
            val rotated = Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
            )
            if (rotated !== bitmap) bitmap.recycle()
            bitmap = rotated
        }
        return bitmap
    }

    /** The photo file itself could not be opened/decoded (per-file IO). */
    class ImageOpenException(message: String) : Exception(message)

    /**
     * Loads a photo for face scanning, trying every reliable route
     * (v0.4.2 — before, a single decode attempt returned null, the worker
     * reported a bare "ছবিটা খোলা যায়নি" with no cause, and 30 such
     * failures aborted the whole scan with zero groups):
     * 1. URI rebuilt from the MediaStore id (stored URI may be stale),
     * 2. ContentResolver.loadThumbnail (API 29+; also handles formats
     *    BitmapFactory cannot decode, e.g. some HEIF/AVIF),
     * 3. stream decode with inSampleSize + EXIF rotation,
     * 4. the stored URI as a last resort.
     * Throws [ImageOpenException] listing every underlying cause.
     */
    fun loadBitmapForItem(
        context: Context,
        item: MediaItem,
        maxDim: Int = 1280
    ): Bitmap {
        val candidates = LinkedHashSet<Uri>()
        if (item.mediaStoreId > 0) {
            candidates += ContentUris.withAppendedId(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                item.mediaStoreId
            )
        }
        if (item.uri.isNotBlank()) {
            runCatching { candidates += Uri.parse(item.uri) }
        }
        val errors = mutableListOf<String>()
        for (uri in candidates) {
            // Thumbnail first: fast, upright, format-tolerant.
            runCatching {
                context.contentResolver.loadThumbnail(
                    uri, Size(maxDim, maxDim), null
                )
            }.onSuccess { bmp ->
                if (bmp.width > 0 && bmp.height > 0) return bmp
            }.onFailure { e ->
                errors += "thumbnail: ${e.javaClass.simpleName}: ${e.message}"
            }
            runCatching { loadUprightBitmap(context, uri, maxDim) }
                .onSuccess { bmp ->
                    if (bmp != null) return bmp
                    errors += "decode: ছবির ডেটা পড়া যায়নি (bounds/decode null)"
                }
                .onFailure { e ->
                    errors += "decode: ${e.javaClass.simpleName}: ${e.message}"
                }
        }
        throw ImageOpenException(
            "ছবিটা খোলা যায়নি: ${item.name} " +
                "(${errors.distinct().joinToString("; ")})"
        )
    }

    // ---------------------------------------------------------- detection

    data class DetectedFace(
        val box: RectF,
        val landmarks: List<PointF?> // eyes, nose, mouth corners (may be null)
    )

    fun createDetector() = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setMinFaceSize(0.05f)
            .build()
    )

    /**
     * Is the unbundled ML Kit face module actually on the phone yet?
     * The manifest meta-data only *requests* the download; until Play
     * Services finishes it, every detect() call fails with
     * MlKitException.UNAVAILABLE. v0.4 never checked, so a first scan
     * could fail on every photo while claiming "সব ছবি স্ক্যান করা হয়ে গেছে".
     * Returns null if the check itself failed.
     */
    fun detectorModuleAvailable(context: Context): Boolean? = runCatching {
        val detector = createDetector()
        try {
            Tasks.await(
                ModuleInstall.getClient(context).areModulesAvailable(detector)
            ).areModulesAvailable()
        } finally {
            detector.close()
        }
    }.getOrNull()

    /**
     * Requests the ML Kit face module via ModuleInstall and waits until it
     * is really available (listener + polling fallback, up to ~4 minutes).
     * Throws with a Bengali message if it cannot be made ready — the caller
     * must then NOT scan or mark anything.
     */
    suspend fun ensureDetectorModule(context: Context) {
        if (detectorModuleAvailable(context) == true) return
        setProgress(
            ScanProgress(
                running = true,
                message = "মুখ চেনার মডেল নামানো হচ্ছে (Google Play Services থেকে)…"
            )
        )
        val detector = createDetector()
        try {
            val client = ModuleInstall.getClient(context)
            val listener = InstallStatusListener { update ->
                val pct = update.progressInfo?.let { info ->
                    if (info.totalBytesToDownload > 0) {
                        (info.bytesDownloaded * 100 /
                            info.totalBytesToDownload).toInt()
                    } else null
                }
                setProgress(
                    ScanProgress(
                        running = true,
                        message = when (update.installState) {
                            ModuleInstallStatusUpdate.InstallState.STATE_DOWNLOADING ->
                                "মুখ চেনার মডেল নামানো হচ্ছে" +
                                    (pct?.let { " $it%" } ?: "") + "…"
                            ModuleInstallStatusUpdate.InstallState.STATE_INSTALLING ->
                                "মুখ চেনার মডেল বসানো হচ্ছে…"
                            ModuleInstallStatusUpdate.InstallState.STATE_DOWNLOAD_PAUSED ->
                                "মডেল নামানো থেমে আছে — ইন্টারনেট/Wi-Fi চালু রাখো"
                            else -> "মুখ চেনার মডেল নামানো হচ্ছে…"
                        }
                    )
                )
            }
            val request = ModuleInstallRequest.newBuilder()
                .addApi(detector)
                .setListener(listener)
                .build()
            val response = Tasks.await(client.installModules(request))
            if (response.areModulesAlreadyInstalled()) return
            // Download runs in Play Services; poll availability until ready.
            val deadline = System.currentTimeMillis() + 4 * 60_000L
            while (System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(3_000)
                if (detectorModuleAvailable(context) == true) return
            }
            throw IllegalStateException(
                "মুখ চেনার মডেল এখনো নামেনি। ইন্টারনেট চালু রেখে " +
                    "কিছুক্ষণ পর আবার \"এখন স্ক্যান করো\" চাপো"
            )
        } finally {
            detector.close()
        }
    }

    /**
     * Runs detection once on a blank image. If the module is missing this
     * throws MlKitException.UNAVAILABLE instead of silently "finding" zero
     * faces in every real photo.
     */
    fun probeDetector(detector: com.google.mlkit.vision.face.FaceDetector) {
        val blank = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            Tasks.await(detector.process(InputImage.fromBitmap(blank, 0)))
        } finally {
            blank.recycle()
        }
    }

    /** Blocking detection; call from a background thread. */
    fun detect(
        detector: com.google.mlkit.vision.face.FaceDetector,
        bitmap: Bitmap
    ): List<DetectedFace> {
        val faces = Tasks.await(
            detector.process(InputImage.fromBitmap(bitmap, 0))
        )
        return faces.mapNotNull { face ->
            val box = face.boundingBox
            // Skip tiny or strongly profile faces: embeddings would be junk.
            if (box.width() < bitmap.width * 0.04f) return@mapNotNull null
            if (abs(face.headEulerAngleY) > 50f) return@mapNotNull null
            fun lm(type: Int): PointF? =
                face.getLandmark(type)?.position
            // v0.4.4: never trust the left/right labels. The model's reference
            // points are image-relative, so order each pair by x position.
            val (eyeA, eyeB) = imageOrder(
                lm(FaceLandmark.LEFT_EYE), lm(FaceLandmark.RIGHT_EYE)
            )
            val (mouthA, mouthB) = imageOrder(
                lm(FaceLandmark.MOUTH_LEFT), lm(FaceLandmark.MOUTH_RIGHT)
            )
            DetectedFace(
                box = RectF(box),
                landmarks = listOf(
                    eyeA, eyeB, lm(FaceLandmark.NOSE_BASE), mouthA, mouthB
                )
            )
        }
    }

    /** Returns the pair as (image-left, image-right). */
    private fun imageOrder(a: PointF?, b: PointF?): Pair<PointF?, PointF?> =
        if (a != null && b != null && a.x > b.x) b to a else a to b

    /**
     * Aligns a face exactly the way the model publisher does
     * (face_detection_tflite FaceDetector.getFaceEmbedding):
     * 1. similarity transform from landmarks (eyes, nose, mouth centre)
     *    to the ArcFace 112x112 template;
     * 2. anisotropic K = [[128/96, 0, -8*128/96], [0, 128/112, 0]]
     *    mapping that template onto Intel's 96x112 template at 128.
     * A single similarity fit straight to the final reference points
     * (v0.4.5 and earlier) cannot satisfy both axes, so crops were
     * squeezed differently from the calibrated warp and same-person
     * scores collapsed. Falls back to a square bbox crop.
     */
    fun alignCrop(bitmap: Bitmap, face: DetectedFace): Bitmap {
        val p = face.landmarks
        val out = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val mouthCentre = if (p[3] != null && p[4] != null) {
            PointF((p[3]!!.x + p[4]!!.x) / 2f, (p[3]!!.y + p[4]!!.y) / 2f)
        } else {
            null
        }
        // ArcFace template (112x112): image-left eye, image-right eye,
        // nose tip, mouth centre (mean of the two lip corners).
        val src = mutableListOf<PointF>()
        val dst = mutableListOf<PointF>()
        if (p[0] != null && p[1] != null) {
            src += p[0]!!; dst += PointF(38.2946f, 51.6963f)
            src += p[1]!!; dst += PointF(73.5318f, 51.5014f)
            if (p[2] != null) {
                src += p[2]!!; dst += PointF(56.0252f, 71.7366f)
            }
            if (mouthCentre != null) {
                src += mouthCentre; dst += PointF(54.1396f, 92.2848f)
            }
        }
        if (src.size >= 2) {
            // Least-squares similarity: dst = [a -b; b a] * src + t
            var sx = 0.0; var sy = 0.0; var dx = 0.0; var dy = 0.0
            for (i in src.indices) {
                sx += src[i].x; sy += src[i].y
                dx += dst[i].x; dy += dst[i].y
            }
            val n = src.size.toDouble()
            sx /= n; sy /= n; dx /= n; dy /= n
            var numA = 0.0; var numB = 0.0; var den = 0.0
            for (i in src.indices) {
                val px = src[i].x - sx
                val py = src[i].y - sy
                val qx = dst[i].x - dx
                val qy = dst[i].y - dy
                numA += px * qx + py * qy
                numB += px * qy - py * qx
                den += px * px + py * py
            }
            if (den > 0) {
                val a = numA / den
                val b = numB / den
                val tx = dx - (a * sx - b * sy)
                val ty = dy - (b * sx + a * sy)
                // Compose with K: x' = kx*x + ox, y' = ky*y.
                val kx = INPUT_SIZE / 96.0
                val ky = INPUT_SIZE / 112.0
                val ox = -8.0 * INPUT_SIZE / 96.0
                val matrix = Matrix()
                matrix.setValues(
                    floatArrayOf(
                        (kx * a).toFloat(), (-kx * b).toFloat(),
                        (kx * tx + ox).toFloat(),
                        (ky * b).toFloat(), (ky * a).toFloat(),
                        (ky * ty).toFloat(),
                        0f, 0f, 1f
                    )
                )
                canvas.drawBitmap(bitmap, matrix, paint)
                return out
            }
        }
        // Fallback: square crop around the box with margin.
        val box = face.box
        val side = max(box.width(), box.height()) * 1.35f
        val cx = box.centerX()
        val cy = box.centerY() - side * 0.05f
        val srcRect = RectF(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2)
        canvas.drawBitmap(
            bitmap,
            android.graphics.Rect(
                srcRect.left.toInt(), srcRect.top.toInt(),
                srcRect.right.toInt(), srcRect.bottom.toInt()
            ),
            RectF(0f, 0f, INPUT_SIZE.toFloat(), INPUT_SIZE.toFloat()),
            paint
        )
        return out
    }

    // ---------------------------------------------------------- clustering

    /**
     * Assigns a face to the best existing person centroid at or above
     * [MATCH_THRESHOLD], otherwise creates a new person. Returns personId.
     * [centroids] is updated in place so a scan run stays consistent.
     */
    suspend fun assignToPerson(
        dao: FaceDao,
        embedding: FloatArray,
        centroids: MutableMap<Long, FloatArray>,
        counts: MutableMap<Long, Int>,
        threshold: Float = MATCH_THRESHOLD
    ): Long {
        var bestId = -1L
        var bestScore = threshold
        for ((personId, centroid) in centroids) {
            val score = cosine(embedding, centroid)
            if (score >= bestScore) {
                bestScore = score
                bestId = personId
            }
        }
        if (bestId == -1L) {
            val newId = dao.insertPerson(
                Person(createdAt = System.currentTimeMillis())
            )
            centroids[newId] = embedding.copyOf()
            counts[newId] = 1
            return newId
        }
        val count = counts[bestId] ?: 1
        val centroid = centroids.getValue(bestId)
        val updated = FloatArray(EMBEDDING_DIM) { i ->
            (centroid[i] * count + embedding[i]) / (count + 1)
        }
        centroids[bestId] = l2Normalize(updated)
        counts[bestId] = count + 1
        return bestId
    }

    /** Rebuilds centroids from stored faces. */
    fun centroidsOf(faces: List<Face>): Pair<MutableMap<Long, FloatArray>, MutableMap<Long, Int>> {
        val sums = mutableMapOf<Long, FloatArray>()
        val counts = mutableMapOf<Long, Int>()
        for (face in faces) {
            val personId = face.personId ?: continue
            if (face.excluded) continue
            val emb = bytesToEmbedding(face.embedding)
            val sum = sums.getOrPut(personId) { FloatArray(EMBEDDING_DIM) }
            for (i in 0 until min(EMBEDDING_DIM, emb.size)) sum[i] += emb[i]
            counts[personId] = (counts[personId] ?: 0) + 1
        }
        val centroids = sums.mapValues { (_, sum) -> l2Normalize(sum) }
            .toMutableMap()
        return centroids to counts
    }

    /**
     * Rebuilds all person groups from stored embeddings at [threshold]
     * (v0.4.3). Greedy centroid assignment (largest faces first, they make
     * the cleanest seeds), then centroid-merge passes so two halves of the
     * same person reunite even if early faces seeded separate groups.
     * Names/hidden/cover survive by majority overlap with the old groups;
     * excluded faces stay excluded. No photo is rescanned.
     */
    /** Returns the number of person groups after regrouping. */
    suspend fun recluster(
        context: Context,
        threshold: Float = Prefs(context).faceThreshold
    ): Int {
        val dao = AppDb.get(context).faceDao()
        val oldPersons = dao.allPersons().associateBy { it.id }
        val faces = dao.allFaces().filter { !it.excluded }
        if (faces.isEmpty()) return 0
        val embs = faces.associate { it.id to bytesToEmbedding(it.embedding) }
        // Manual separations (v0.4.9): pairs that must never end up in
        // the same cluster again, whatever the threshold says.
        val cannotLink = mutableMapOf<Long, MutableSet<Long>>()
        for (pair in Prefs(context).faceCannotLink) {
            val parts = pair.split(":")
            val a = parts.getOrNull(0)?.toLongOrNull() ?: continue
            val b = parts.getOrNull(1)?.toLongOrNull() ?: continue
            cannotLink.getOrPut(a) { mutableSetOf() } += b
            cannotLink.getOrPut(b) { mutableSetOf() } += a
        }
        fun blocked(faceId: Long, cluster: List<Face>): Boolean {
            val banned = cannotLink[faceId] ?: return false
            return cluster.any { it.id in banned }
        }
        val ordered = faces.sortedByDescending {
            (it.right - it.left) * (it.bottom - it.top)
        }
        // cluster index -> member face ids; centroid maintained incrementally
        val members = mutableListOf<MutableList<Face>>()
        val centroids = mutableListOf<FloatArray>()
        for (face in ordered) {
            val emb = embs.getValue(face.id)
            var best = -1
            var bestScore = threshold
            for (i in centroids.indices) {
                if (blocked(face.id, members[i])) continue
                val score = cosine(emb, centroids[i])
                if (score >= bestScore) {
                    bestScore = score
                    best = i
                }
            }
            if (best == -1) {
                members.add(mutableListOf(face))
                centroids.add(emb.copyOf())
            } else {
                val n = members[best].size
                val c = centroids[best]
                centroids[best] = l2Normalize(
                    FloatArray(EMBEDDING_DIM) { (c[it] * n + emb[it]) / (n + 1) }
                )
                members[best].add(face)
            }
        }
        // Merge passes: reunite clusters whose centroids match.
        var merged = true
        while (merged && members.size > 1) {
            merged = false
            outer@ for (i in members.indices) {
                for (j in i + 1 until members.size) {
                    if (!members[j].any { blocked(it.id, members[i]) } &&
                        cosine(centroids[i], centroids[j]) >= threshold
                    ) {
                        val ni = members[i].size
                        val nj = members[j].size
                        centroids[i] = l2Normalize(
                            FloatArray(EMBEDDING_DIM) {
                                (centroids[i][it] * ni + centroids[j][it] * nj) /
                                    (ni + nj)
                            }
                        )
                        members[i].addAll(members[j])
                        members.removeAt(j)
                        centroids.removeAt(j)
                        merged = true
                        break@outer
                    }
                }
            }
        }
        // Write back: fresh person rows, identity carried by majority overlap.
        dao.deleteAllPersons()
        for (cluster in members) {
            val overlap = cluster.mapNotNull { it.personId }
                .groupingBy { it }.eachCount()
            val donor = overlap.entries.sortedByDescending { it.value }
                .firstNotNullOfOrNull { (oldId, _) ->
                    oldPersons[oldId]?.takeIf { !it.name.isNullOrBlank() }
                }
            val hiddenVotes = overlap.entries.sumOf { (oldId, n) ->
                if (oldPersons[oldId]?.hidden == true) n else 0
            }
            val cover = cluster.maxByOrNull {
                (it.right - it.left) * (it.bottom - it.top)
            }!!
            val newId = dao.insertPerson(
                Person(
                    name = donor?.name,
                    coverFaceId = cover.id,
                    hidden = hiddenVotes * 2 > cluster.size,
                    createdAt = System.currentTimeMillis()
                )
            )
            for (face in cluster) {
                if (face.personId != newId) {
                    dao.updateFace(face.copy(personId = newId))
                }
            }
        }
        Log.i(TAG, "recluster done: ${faces.size} faces -> ${members.size} people")
        return members.size
    }

    /**
     * On-phone self-test (v0.4.7): re-embeds the largest stored face
     * from its photo and reports (same crop again, horizontally
     * flipped crop, nearest other group). Offline the model scores
     * ~0.69 same-person / ~0.23 different, and identical crops must
     * score ~1.0; anything far from that on the phone pinpoints
     * whether the model, the crop, or the stored embeddings are bad.
     */
    suspend fun selfTest(context: Context): String {
        val db = AppDb.get(context)
        val faces = db.faceDao().allFaces().filter { !it.excluded }
        if (faces.isEmpty()) return "পরীক্ষা: এখনো কোনো মুখ স্ক্যান হয়নি"
        val biggest = faces.maxByOrNull {
            (it.right - it.left) * (it.bottom - it.top)
        }!!
        val item = db.mediaDao().all().firstOrNull { it.id == biggest.mediaId }
            ?: return "পরীক্ষা: মুখের ছবিটা পাওয়া যাচ্ছে না"
        val bitmap = loadBitmapForItem(context, item)
        try {
            val detector = createDetector()
            val detected = detect(detector, bitmap)
            if (detected.isEmpty()) {
                return "পরীক্ষা: ওই ছবিতে এখন মুখই পাওয়া যাচ্ছে না"
            }
            val det = detected.maxByOrNull { it.box.width() * it.box.height() }!!
            val crop = alignCrop(bitmap, det)
            val flipMatrix = Matrix().apply { setScale(-1f, 1f) }
            val flipped = Bitmap.createBitmap(
                crop, 0, 0, crop.width, crop.height, flipMatrix, true
            )
            Embedder(context).use { embedder ->
                val a = embedder.embed(crop)
                val b = embedder.embed(crop)
                val c = embedder.embed(flipped)
                val stored = bytesToEmbedding(biggest.embedding)
                // Nearest other face in the whole library.
                var nearest = -1f
                for (face in faces) {
                    if (face.id == biggest.id) continue
                    val s = cosine(a, bytesToEmbedding(face.embedding))
                    if (s > nearest) nearest = s
                }
                fun pct(v: Float) = (v * 100).toInt()
                return "পরীক্ষা: একই ক্রপ আবার ${pct(cosine(a, b))}% · " +
                    "উল্টানো ক্রপ ${pct(cosine(a, c))}% · " +
                    "জমা এমবেডিংয়ের সঙ্গে ${pct(cosine(a, stored))}% · " +
                    "সবচেয়ে কাছের অন্য মুখ ${pct(nearest)}%"
            }
        } finally {
            bitmap.recycle()
        }
    }

    data class MergeSuggestion(
        val personA: Long,
        val personB: Long,
        val score: Float
    )

    /**
     * Pairs of groups just below the match threshold — probably the same
     * person split in two. Shown in People as "একই মানুষ হতে পারে?"
     * Dismissed pairs (prefs) are not suggested again.
     */
    suspend fun mergeSuggestions(context: Context): List<MergeSuggestion> {
        val prefs = Prefs(context)
        val dao = AppDb.get(context).faceDao()
        val faces = dao.allFaces().filter { !it.excluded && it.personId != null }
        val (centroids, counts) = centroidsOf(faces)
        val ids = centroids.keys.filter { (counts[it] ?: 0) >= 1 }
        val dismissed = prefs.faceMergeDismissed
        val out = mutableListOf<MergeSuggestion>()
        for (i in ids.indices) {
            for (j in i + 1 until ids.size) {
                val a = ids[i]
                val b = ids[j]
                val key = "${min(a, b)}:${max(a, b)}"
                if (key in dismissed) continue
                val score = cosine(centroids.getValue(a), centroids.getValue(b))
                if (score < prefs.faceThreshold) {
                    out.add(MergeSuggestion(a, b, score))
                }
            }
        }
        return out.sortedByDescending { it.score }.take(5)
    }

    // ---------------------------------------------- name claims (v0.4.3 heal)

    /**
     * When the v3 self-heal deletes garbage embeddings, names/hidden flags
     * the user already set are kept as "claims" keyed by the cover photo +
     * face position. As that photo is re-embedded, the claim reattaches the
     * name to the new group. Stored as JSON in prefs.
     */
    data class NameClaim(
        val name: String?,
        val hidden: Boolean,
        val mediaId: Long,
        val cx: Float,
        val cy: Float
    )

    fun saveNameClaims(prefs: Prefs, claims: List<NameClaim>) {
        val arr = org.json.JSONArray()
        for (c in claims) {
            arr.put(
                org.json.JSONObject()
                    .put("name", c.name ?: org.json.JSONObject.NULL)
                    .put("hidden", c.hidden)
                    .put("mediaId", c.mediaId)
                    .put("cx", c.cx.toDouble())
                    .put("cy", c.cy.toDouble())
            )
        }
        prefs.faceNameClaims = arr.toString()
    }

    fun loadNameClaims(prefs: Prefs): MutableList<NameClaim> {
        val raw = prefs.faceNameClaims
        if (raw.isBlank()) return mutableListOf()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            MutableList(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                NameClaim(
                    name = if (o.isNull("name")) null else o.optString("name"),
                    hidden = o.optBoolean("hidden"),
                    mediaId = o.optLong("mediaId"),
                    cx = o.optDouble("cx").toFloat(),
                    cy = o.optDouble("cy").toFloat()
                )
            }
        }.getOrDefault(mutableListOf())
    }
}

// ------------------------------------------------------------------ worker

object FaceScheduler {
    private const val UNIQUE_SCAN = "face-scan"
    private const val UNIQUE_PERIODIC = "face-scan-periodic"
    const val KEY_MANUAL = "manual"

    /** Manual scan: runs now, no charging constraint. Retries skipped photos. */
    fun enqueueNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<FaceScanWorker>()
            .setInputData(
                androidx.work.workDataOf(KEY_MANUAL to true)
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_SCAN, ExistingWorkPolicy.KEEP, request
        )
    }

    /** Restart scan from scratch (after clearing scanned marks). */
    fun restartNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<FaceScanWorker>()
            .setInputData(
                androidx.work.workDataOf(KEY_MANUAL to true)
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_SCAN, ExistingWorkPolicy.REPLACE, request
        )
    }

    /** Background scan for new photos: charging + idle friendly. */
    fun schedulePeriodic(context: Context) {
        if (!Prefs(context).faceEnabled) return
        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .build()
        val request = PeriodicWorkRequestBuilder<FaceScanWorker>(12, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request
        )
    }

    fun pause(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_SCAN)
        FaceEngine.setProgress(
            FaceEngine.progress.value.copy(
                running = false, message = "স্ক্যান থামানো হয়েছে"
            )
        )
    }

    fun cancelAll(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(UNIQUE_SCAN)
        wm.cancelUniqueWork(UNIQUE_PERIODIC)
    }
}

class FaceScanWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val prefs = Prefs(context)
        if (!prefs.faceEnabled) return Result.success()
        if (!MediaScanner.hasImagePermission(context)) {
            // v0.4.2: say so clearly instead of failing every photo open.
            val msg = "ছবির পারমিশন দেওয়া নেই — সেটিংস থেকে অ্যাপটাকে " +
                "ছবির অনুমতি দাও, তারপর আবার স্ক্যান করো"
            saveDiagnostics(prefs, 0, 0, 0, prefs.faceDiagFaces, msg)
            FaceEngine.setProgress(
                FaceEngine.ScanProgress(running = false, message = msg)
            )
            return Result.success()
        }

        val db = AppDb.get(context)
        val mediaDao = db.mediaDao()
        val faceDao = db.faceDao()

        try {
            // Self-heals, once per scan-pipeline version:
            // v2: photos marked "scanned" with zero faces may never have
            // been detected (module not downloaded, errors swallowed).
            // v3 (v0.4.3): landmark left/right were swapped, so every
            // embedding computed before is garbage (203 faces -> 203
            // singleton groups; offline check showed zero identity
            // separation, so re-grouping old embeddings cannot work).
            // Delete faces/persons and re-embed ONLY the photos that had
            // faces; zero-face photos keep their scanned mark, and the
            // unscanned remainder simply continues. Names/hidden flags
            // survive as claims reattached during the rescan.
            if (prefs.faceScanVersion < 2) {
                val cleared = faceDao.deleteScannedWithNoFaces()
                Log.i(TAG, "self-heal v2: cleared $cleared wrongly-scanned rows")
            }
            if (prefs.faceScanVersion < FaceEngine.SCAN_VERSION) {
                val oldPersons = faceDao.allPersons()
                val oldFaces = faceDao.allFaces()
                val faceById = oldFaces.associateBy { it.id }
                val claims = oldPersons.mapNotNull { person ->
                    if (person.name.isNullOrBlank() && !person.hidden) {
                        return@mapNotNull null
                    }
                    val cover = faceById[person.coverFaceId]
                        ?: oldFaces.firstOrNull { it.personId == person.id }
                        ?: return@mapNotNull null
                    FaceEngine.NameClaim(
                        name = person.name,
                        hidden = person.hidden,
                        mediaId = cover.mediaId,
                        cx = (cover.left + cover.right) / 2f,
                        cy = (cover.top + cover.bottom) / 2f
                    )
                }
                if (claims.isNotEmpty()) {
                    FaceEngine.saveNameClaims(prefs, claims)
                }
                faceDao.deleteAllFaces()
                faceDao.deleteAllPersons()
                val redo = faceDao.deleteScannedWithFaces()
                prefs.faceNeedsRegroup = true
                Log.i(
                    TAG,
                    "self-heal v3: ${oldFaces.size} garbage embeddings " +
                        "dropped, $redo photos to re-embed, " +
                        "${claims.size} name claims kept"
                )
                prefs.faceScanVersion = FaceEngine.SCAN_VERSION
                // v5: a threshold left at an extreme from slider
                // experiments must not poison the fresh grouping.
                prefs.faceThreshold = FaceEngine.MATCH_THRESHOLD
            }

            if (inputData.getBoolean(FaceScheduler.KEY_MANUAL, false)) {
                // Manual scan: retry photos previously skipped as
                // unopenable (permission may have been granted since).
                faceDao.deleteSkippedScanned()
            }

            // The ML Kit detector module must really be on the phone before
            // any photo is touched; otherwise every detection fails.
            FaceEngine.ensureDetectorModule(context)

            if (!FaceEngine.isModelReady(context)) {
                FaceEngine.setProgress(
                    FaceEngine.ScanProgress(
                        running = true, message = "ফেস মডেল নামানো হচ্ছে…"
                    )
                )
                FaceEngine.downloadModel(context) { done, total ->
                    // The pinned URL serves chunked (no Content-Length), so
                    // total may be -1: show MB downloaded instead of a
                    // percent that never moves (v0.4 looked hung).
                    FaceEngine.setProgress(
                        FaceEngine.ScanProgress(
                            running = true,
                            message = if (total > 0) {
                                "ফেস মডেল নামানো হচ্ছে ${(done * 100 / total)}%…"
                            } else {
                                "ফেস মডেল নামানো হচ্ছে " +
                                    "${done / (1024 * 1024)} MB…"
                            }
                        )
                    )
                }
            }

            val scanned = faceDao.allScanned().associateBy { it.mediaId }
            val photos = mediaDao.all()
                .filter { it.type == MediaType.IMAGE && !it.localDeleted }
                .filter {
                    !(prefs.faceSkipScreenshots &&
                        it.folder.contains("screenshot", ignoreCase = true))
                }
                // Camera/people folders first so groups appear early,
                // newest first inside each band (v0.4.2; before, the 30
                // newest files — downloads/QR images — poisoned the run).
                .sortedWith(
                    compareBy<MediaItem> { item ->
                        val f = item.folder.lowercase()
                        val path = item.relativePath.lowercase()
                        when {
                            "camera" in f || "dcim" in path -> 0
                            "whatsapp" in f && "image" in f -> 1
                            "picture" in path || "photo" in f -> 2
                            "download" in f -> 4
                            else -> 3
                        }
                    }.thenByDescending { it.dateTaken }
                )
            val todo = photos.filter { item ->
                val done = scanned[item.id]
                done == null || done.dateModified != item.dateModified
            }
            val alreadyDone = photos.size - todo.size
            var facesFound = faceDao.allFaces().size

            FaceEngine.setProgress(
                FaceEngine.ScanProgress(
                    running = true,
                    scanned = alreadyDone,
                    total = photos.size,
                    facesFound = facesFound
                )
            )
            if (todo.isEmpty()) {
                if (prefs.faceNeedsRegroup) {
                    // Heal rescan already finished earlier; group now.
                    FaceEngine.recluster(context)
                    prefs.faceNeedsRegroup = false
                }
                saveDiagnostics(prefs, photos.size, 0, 0, facesFound, "")
                FaceEngine.setProgress(
                    FaceEngine.ScanProgress(
                        running = false,
                        scanned = photos.size,
                        total = photos.size,
                        facesFound = facesFound,
                        message = if (photos.isEmpty()) {
                            "স্ক্যান করার মতো ছবি পাওয়া যায়নি (০টি) — " +
                                "ছবির পারমিশন দেওয়া আছে কিনা দেখো"
                        } else {
                            "সব ছবি স্ক্যান করা হয়ে গেছে " +
                                "(${photos.size}টি ছবি, ${facesFound}টি মুখ)"
                        }
                    )
                )
                return Result.success()
            }

            val detector = FaceEngine.createDetector()
            val embedder = FaceEngine.Embedder(context)
            var attempted = 0
            var errors = 0
            var skipped = 0
            var firstError = ""
            var aborted = false
            try {
                // Fail fast (and mark nothing) if the detector module is
                // somehow still unavailable.
                FaceEngine.probeDetector(detector)
                val (centroids, counts) =
                    FaceEngine.centroidsOf(faceDao.allFaces())
                var processed = alreadyDone
                var consecutiveErrors = 0
                for (item in todo) {
                    if (isStopped) {
                        saveDiagnostics(
                            prefs, photos.size, attempted, errors,
                            facesFound, firstError, skipped
                        )
                        FaceEngine.setProgress(
                            FaceEngine.ScanProgress(
                                running = false,
                                scanned = processed,
                                total = photos.size,
                                facesFound = facesFound,
                                errors = errors,
                                message = "স্ক্যান থামানো হয়েছে"
                            )
                        )
                        return Result.success()
                    }
                    attempted++
                    var foundHere = 0
                    var succeeded = false
                    try {
                        val bitmap = FaceEngine.loadBitmapForItem(
                            context, item
                        )
                        try {
                            val detected = FaceEngine.detect(detector, bitmap)
                            // Photo changed since last scan: replace its faces.
                            faceDao.deleteFacesForMedia(item.id)
                            for (det in detected) {
                                val crop = FaceEngine.alignCrop(bitmap, det)
                                val embedding = embedder.embed(crop)
                                crop.recycle()
                                val personId = FaceEngine.assignToPerson(
                                    faceDao, embedding, centroids, counts,
                                    prefs.faceThreshold
                                )
                                val faceId = faceDao.insertFace(
                                    Face(
                                        mediaId = item.id,
                                        personId = personId,
                                        left = (det.box.left / bitmap.width)
                                            .coerceIn(0f, 1f),
                                        top = (det.box.top / bitmap.height)
                                            .coerceIn(0f, 1f),
                                        right = (det.box.right / bitmap.width)
                                            .coerceIn(0f, 1f),
                                        bottom = (det.box.bottom / bitmap.height)
                                            .coerceIn(0f, 1f),
                                        embedding = FaceEngine
                                            .embeddingToBytes(embedding)
                                    )
                                )
                                // First face of a person becomes its cover.
                                var person = faceDao.allPersons()
                                    .firstOrNull { it.id == personId }
                                if (person != null && person.coverFaceId == 0L) {
                                    person = person.copy(coverFaceId = faceId)
                                    faceDao.updatePerson(person)
                                }
                                // Reattach a name/hidden claim preserved
                                // across the v3 heal (same photo, same spot).
                                if (person != null &&
                                    person.name.isNullOrBlank()
                                ) {
                                    val claims =
                                        FaceEngine.loadNameClaims(prefs)
                                    val cx = (det.box.centerX() / bitmap.width)
                                    val cy = (det.box.centerY() / bitmap.height)
                                    val claim = claims.firstOrNull {
                                        it.mediaId == item.id &&
                                            abs(it.cx - cx) < 0.15f &&
                                            abs(it.cy - cy) < 0.15f
                                    }
                                    if (claim != null) {
                                        faceDao.updatePerson(
                                            person.copy(
                                                name = claim.name,
                                                hidden = claim.hidden
                                            )
                                        )
                                        claims.remove(claim)
                                        FaceEngine.saveNameClaims(prefs, claims)
                                    }
                                }
                                foundHere++
                            }
                        } finally {
                            bitmap.recycle()
                        }
                        succeeded = true
                    } catch (e: FaceEngine.ImageOpenException) {
                        // Per-file IO problem (v0.4.2): skip this photo,
                        // count it, and CONTINUE. Before, 30 unopenable
                        // newest files aborted the whole scan at 0 groups.
                        // faceCount=-1 = skipped; a manual scan retries it.
                        skipped++
                        if (firstError.isEmpty()) {
                            firstError = e.message ?: "ছবি খোলা যায়নি"
                        }
                        Log.w(TAG, "face scan skipped ${item.name}", e)
                        faceDao.insertScanned(
                            FaceScanned(
                                mediaId = item.id,
                                dateModified = item.dateModified,
                                faceCount = -1,
                                scannedAt = System.currentTimeMillis()
                            )
                        )
                        processed++
                    } catch (e: Exception) {
                        // Detector/model failure: NEVER mark the photo as
                        // scanned (v0.4 bug). The circuit breaker below is
                        // only for these systematic failures, not IO skips.
                        errors++
                        consecutiveErrors++
                        if (firstError.isEmpty()) {
                            firstError = "${e.javaClass.simpleName}: ${e.message}"
                        }
                        Log.w(TAG, "face scan failed for ${item.name}", e)
                        if (e is MlKitException &&
                            e.errorCode == MlKitException.UNAVAILABLE
                        ) {
                            // Detector module vanished mid-scan: stop and
                            // retry later instead of failing every photo.
                            aborted = true
                            break
                        }
                        if (consecutiveErrors >= 30 && facesFound == 0) {
                            // Something is systematically broken; don't burn
                            // through the whole library failing.
                            aborted = true
                            break
                        }
                    }
                    if (succeeded) {
                        consecutiveErrors = 0
                        faceDao.insertScanned(
                            FaceScanned(
                                mediaId = item.id,
                                dateModified = item.dateModified,
                                faceCount = foundHere,
                                scannedAt = System.currentTimeMillis()
                            )
                        )
                        facesFound += foundHere
                        processed++
                    }
                    if (attempted % 10 == 0 || attempted == todo.size) {
                        FaceEngine.setProgress(
                            FaceEngine.ScanProgress(
                                running = true,
                                scanned = processed,
                                total = photos.size,
                                facesFound = facesFound,
                                errors = errors
                            )
                        )
                    }
                }
            } finally {
                embedder.close()
                detector.close()
            }

            saveDiagnostics(
                prefs, photos.size, attempted, errors, facesFound,
                firstError, skipped
            )
            FaceEngine.setProgress(
                FaceEngine.ScanProgress(
                    running = false,
                    scanned = alreadyDone + (attempted - errors),
                    total = photos.size,
                    facesFound = facesFound,
                    errors = errors,
                    message = when {
                        aborted ->
                            "স্ক্যান থামানো হয়েছে — সমস্যা হচ্ছে: $firstError\n" +
                                "ইন্টারনেট চালু রেখে আবার \"এখন স্ক্যান করো\" চাপো"
                        errors > 0 ->
                            "স্ক্যান শেষ — ${facesFound}টি মুখ পাওয়া গেছে, " +
                                "কিন্তু ${errors}টি ছবিতে সমস্যা হয়েছে " +
                                "(আবার স্ক্যান করলে ওগুলো আবার চেষ্টা হবে)"
                        skipped > 0 ->
                            "স্ক্যান শেষ — ${facesFound}টি মুখ পাওয়া গেছে। " +
                                "${skipped}টি ছবি খোলা যায়নি বলে বাদ গেছে"
                        else ->
                            "স্ক্যান শেষ — ${photos.size}টি ছবিতে " +
                                "${facesFound}টি মুখ পাওয়া গেছে"
                    }
                )
            )
            if (aborted) return Result.retry()
            if (prefs.faceNeedsRegroup && errors == 0) {
                // Heal rescan complete: rebuild groups from the fresh
                // embeddings in one pass (better than incremental order).
                FaceEngine.recluster(context)
                prefs.faceNeedsRegroup = false
            }
            // Fresh groups/names should reach the index backup too.
            IndexBackupScheduler.enqueueNow(context)
            return Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "face scan failed", e)
            saveDiagnostics(
                prefs, prefs.faceDiagEligible, 0, 1,
                prefs.faceDiagFaces,
                "${e.javaClass.simpleName}: ${e.message}"
            )
            FaceEngine.setProgress(
                FaceEngine.ScanProgress(
                    running = false,
                    message = "ফেস স্ক্যানে সমস্যা: ${e.message}"
                )
            )
            return Result.retry()
        }
    }

    private fun saveDiagnostics(
        prefs: Prefs,
        eligible: Int,
        attempted: Int,
        errors: Int,
        faces: Int,
        firstError: String,
        skipped: Int = 0
    ) {
        prefs.faceDiagAt = System.currentTimeMillis()
        prefs.faceDiagEligible = eligible
        prefs.faceDiagAttempted = attempted
        prefs.faceDiagErrors = errors
        prefs.faceDiagFaces = faces
        prefs.faceDiagFirstError = firstError
        prefs.faceDiagSkipped = skipped
    }

    companion object {
        private const val TAG = "FaceScanWorker"
    }
}
