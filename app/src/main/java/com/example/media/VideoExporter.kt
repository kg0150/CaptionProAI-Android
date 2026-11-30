package com.example.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.example.model.CaptionPhrase
import com.example.model.CaptionStyleConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface ExporterEvent {
    data class Progress(val progress: Float, val message: String) : ExporterEvent
    data class Completed(val uri: Uri, val fileName: String, val sizeBytes: Long) : ExporterEvent
    data class Failed(val error: String) : ExporterEvent
}

@UnstableApi
class DynamicCaptionBitmapOverlay(
    private val phrases: List<CaptionPhrase>,
    private val style: CaptionStyleConfig,
    private val typeface: Typeface
) : BitmapOverlay() {

    private var overlayWidth = 1080
    private var overlayHeight = 1920
    private var bitmapA: Bitmap? = null
    private var bitmapB: Bitmap? = null
    private var transparentBitmap: Bitmap? = null
    private var useA = true

    private var lastKey: String? = null
    private var lastReturnedBitmap: Bitmap? = null

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        val maxDim = maxOf(videoSize.width, videoSize.height).coerceAtLeast(1)
        val downscale = if (maxDim > 1920) 1920f / maxDim.toFloat() else 1f
        overlayWidth = (videoSize.width * downscale).toInt().coerceAtLeast(64)
        overlayHeight = (videoSize.height * downscale).toInt().coerceAtLeast(64)

        recycleBitmaps()
        // Keep transparentBitmap the exact same dimensions so getTextureSize() stays constant across all frames
        transparentBitmap = Bitmap.createBitmap(overlayWidth, overlayHeight, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
        }
        bitmapA = Bitmap.createBitmap(overlayWidth, overlayHeight, Bitmap.Config.ARGB_8888)
        bitmapB = Bitmap.createBitmap(overlayWidth, overlayHeight, Bitmap.Config.ARGB_8888)
        lastKey = null
        lastReturnedBitmap = transparentBitmap
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val fallback = transparentBitmap ?: Bitmap.createBitmap(overlayWidth, overlayHeight, Bitmap.Config.ARGB_8888)
        val currentMs = presentationTimeUs / 1000L
        val phrase = CaptionRenderer.findActivePhrase(phrases, currentMs)
        if (phrase == null) {
            lastKey = "EMPTY"
            lastReturnedBitmap = fallback
            return fallback
        }

        val wordIdx = CaptionRenderer.findActiveWordIndex(phrase, currentMs)
        val key = "${phrase.id}_$wordIdx"
        if (key == lastKey) {
            return lastReturnedBitmap ?: fallback
        }

        val target = if (useA) bitmapA else bitmapB
        useA = !useA
        if (target == null) return fallback

        val canvas = Canvas(target)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        CaptionRenderer.drawPhrase(
            canvas = canvas,
            canvasWidth = overlayWidth,
            canvasHeight = overlayHeight,
            phrase = phrase,
            activeWordIndex = wordIdx,
            config = style,
            baseTypeface = typeface
        )

        lastKey = key
        lastReturnedBitmap = target
        return target
    }

    override fun release() {
        super.release()
        recycleBitmaps()
    }

    private fun recycleBitmaps() {
        bitmapA?.recycle()
        bitmapB?.recycle()
        transparentBitmap?.recycle()
        bitmapA = null
        bitmapB = null
        transparentBitmap = null
        lastReturnedBitmap = null
    }
}

@UnstableApi
class VideoExporter(private val context: Context) {

    private var activeTransformer: Transformer? = null

    fun exportVideo(
        sourceUri: Uri,
        phrases: List<CaptionPhrase>,
        style: CaptionStyleConfig
    ): Flow<ExporterEvent> = callbackFlow {
        val mainHandler = Handler(Looper.getMainLooper())
        val typeface = ResourcesCompat.getFont(context, style.fontOption.fontRes) ?: Typeface.DEFAULT_BOLD
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outputFileName = "CaptionPro_$timeStamp.mp4"
        val cacheOutFile = File(context.cacheDir, outputFileName)
        if (cacheOutFile.exists()) cacheOutFile.delete()

        val overlay = DynamicCaptionBitmapOverlay(
            phrases = phrases,
            style = style,
            typeface = typeface
        )
        val videoEffects: List<Effect> = listOf(OverlayEffect(listOf(overlay)))
        val editedMediaItem = EditedMediaItem.Builder(MediaItem.fromUri(sourceUri))
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val progressHolder = ProgressHolder()
        var progressRunnable: Runnable? = null

        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                progressRunnable?.let { mainHandler.removeCallbacks(it) }
                launch(Dispatchers.IO) {
                    try {
                        trySend(ExporterEvent.Progress(0.96f, "Saving video to Gallery..."))
                        val savedUri = saveFileToMediaStore(cacheOutFile, outputFileName)
                        val size = cacheOutFile.length()
                        cacheOutFile.delete()
                        trySend(ExporterEvent.Completed(savedUri, outputFileName, size))
                    } catch (e: Exception) {
                        cacheOutFile.delete()
                        trySend(ExporterEvent.Failed(e.localizedMessage ?: "Failed to save video to Gallery."))
                    } finally {
                        close()
                    }
                }
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException
            ) {
                progressRunnable?.let { mainHandler.removeCallbacks(it) }
                cacheOutFile.delete()
                trySend(
                    ExporterEvent.Failed(
                        exportException.localizedMessage ?: "Video export failed during encoding."
                    )
                )
                close()
            }
        }

        mainHandler.post {
            try {
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .addListener(listener)
                    .build()
                activeTransformer = transformer

                trySend(ExporterEvent.Progress(0.02f, "Rendering captions onto video frames..."))
                transformer.start(editedMediaItem, cacheOutFile.absolutePath)

                val runnable = object : Runnable {
                    override fun run() {
                        val state = transformer.getProgress(progressHolder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            val pct = (progressHolder.progress / 100f).coerceIn(0.02f, 0.94f)
                            trySend(
                                ExporterEvent.Progress(
                                    pct,
                                    "Embedding captions (${progressHolder.progress}%)..."
                                )
                            )
                        }
                        if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                            mainHandler.postDelayed(this, 200L)
                        }
                    }
                }
                progressRunnable = runnable
                mainHandler.postDelayed(runnable, 200L)
            } catch (e: Exception) {
                cacheOutFile.delete()
                trySend(ExporterEvent.Failed(e.localizedMessage ?: "Could not start video export."))
                close()
            }
        }

        awaitClose {
            mainHandler.post {
                progressRunnable?.let { mainHandler.removeCallbacks(it) }
                runCatching { activeTransformer?.cancel() }
                activeTransformer = null
            }
            if (cacheOutFile.exists()) {
                cacheOutFile.delete()
            }
        }
    }

    fun cancelExport() {
        Handler(Looper.getMainLooper()).post {
            runCatching { activeTransformer?.cancel() }
            activeTransformer = null
        }
    }

    private suspend fun saveFileToMediaStore(sourceFile: File, displayName: String): Uri =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(
                        MediaStore.Video.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_MOVIES}/CaptionProAI"
                    )
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Could not create MediaStore entry.")
                try {
                    resolver.openOutputStream(itemUri)?.use { out ->
                        sourceFile.inputStream().use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Could not open MediaStore output stream.")

                    val publishValues = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
                    }
                    resolver.update(itemUri, publishValues, null, null)
                    itemUri
                } catch (e: Exception) {
                    resolver.delete(itemUri, null, null)
                    throw e
                }
            } else {
                @Suppress("DEPRECATION")
                val moviesDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "CaptionProAI"
                ).apply { mkdirs() }
                val destFile = File(moviesDir, displayName)
                sourceFile.inputStream().use { input ->
                    destFile.outputStream().use { out -> input.copyTo(out) }
                }
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    @Suppress("DEPRECATION")
                    put(MediaStore.Video.Media.DATA, destFile.absolutePath)
                }
                resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: Uri.fromFile(destFile)
            }
        }
}
