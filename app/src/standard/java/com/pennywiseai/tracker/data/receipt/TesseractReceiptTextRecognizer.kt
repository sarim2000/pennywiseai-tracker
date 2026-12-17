package com.pennywiseai.tracker.data.receipt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tesseract with its English model shipped in the APK. It runs on the device and has no
 * network code: the photo, its text and any usage data never leave the phone. Latin
 * script only for now: Arabic or Devanagari text isn't read. The photo is read at most
 * [MAX_SIDE] px on its long side, and its text is never logged.
 */
@Singleton
class TesseractReceiptTextRecognizer @Inject constructor(
    @ApplicationContext private val context: Context
) : ReceiptTextRecognizer {
    override val isAvailable: Boolean = true

    // The engine reads one photo at a time on a thread of its own, which goes when idle.
    private val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "receipt-ocr") }
        .apply { allowCoreThreadTimeOut(true) }

    override suspend fun recognize(uri: Uri): List<String>? = try {
        val bitmap = withContext(Dispatchers.IO) { decode(uri) }
        if (bitmap == null) null else read(bitmap)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Receipt text recognition failed", e)
        null
    } catch (e: LinkageError) {
        // No native library for this device's CPU: the form works without a scan.
        Log.w(TAG, "Receipt text recognition isn't available", e)
        null
    }

    /**
     * [bitmap]'s text lines, read on [worker]. Tesseract doesn't follow coroutine
     * cancellation, so a cancelled caller stops waiting at once and tells the engine to
     * stop; the bitmap is released only once the engine is done with it.
     */
    private suspend fun read(bitmap: Bitmap): List<String>? = suspendCancellableCoroutine { cont ->
        val reading = Reading()
        cont.invokeOnCancellation { reading.stop() }
        worker.execute {
            val result = runCatching { if (cont.isActive) reading.run(bitmap) else null }
            bitmap.recycle()
            cont.resumeWith(result)
        }
    }

    /** One photo's reading; [stop] may come from another thread before, while or after it runs. */
    private inner class Reading {
        private var engine: TessBaseAPI? = null
        private var stopped = false

        fun run(bitmap: Bitmap): List<String>? {
            val data = modelDir() ?: return null
            val tess = TessBaseAPI()
            try {
                synchronized(this) {
                    if (stopped) return null
                    engine = tess
                }
                if (!tess.init(data.path, LANGUAGE, TessBaseAPI.OEM_LSTM_ONLY)) {
                    Log.w(TAG, "Tesseract couldn't load its model")
                    return null
                }
                // A receipt is one block of rows, so each label stays on a line with its figure;
                // the automatic layout modes split the labels and the figures into two columns.
                tess.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
                // The wide gap between a label and its figure stays wide, so two figures
                // far apart aren't read as one grouped by a space.
                tess.setVariable("preserve_interword_spaces", "1")
                tess.setVariable("user_defined_dpi", "300")
                tess.setImage(bitmap)
                val text = tess.utF8Text
                if (synchronized(this) { stopped }) return null
                return text?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }
            } finally {
                synchronized(this) { engine = null }
                tess.recycle()
            }
        }

        @Synchronized
        fun stop() {
            stopped = true
            engine?.stop()
        }
    }

    /**
     * The directory holding `tessdata/`. Tesseract reads its model from a file, so the
     * APK's copy is written out once per installed version of the app; null when it can't be.
     */
    private fun modelDir(): File? {
        val root = File(context.noBackupFilesDir, "tesseract")
        val model = File(root, "tessdata/$LANGUAGE.traineddata")
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        if (model.isFile && model.lastModified() >= installed) return root
        model.parentFile?.mkdirs()
        val copy = File(model.path + ".tmp")
        context.assets.open("tessdata/$LANGUAGE.traineddata").use { from -> copy.outputStream().use { from.copyTo(it) } }
        if (!copy.renameTo(model)) {
            copy.delete()
            Log.w(TAG, "Tesseract's model couldn't be written")
            return null
        }
        return root
    }

    /** The photo upright, scaled down by a power of two to fit [MAX_SIDE]. */
    private fun decode(uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only decode always returns null; it just fills in outWidth/outHeight.
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            Log.w(TAG, "Receipt photo couldn't be decoded")
            return null
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        // Tesseract only takes ARGB_8888.
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (decoded == null) {
            Log.w(TAG, "Receipt photo couldn't be decoded")
            return null
        }
        val bitmap = if (decoded.config == Bitmap.Config.ARGB_8888) decoded
        else decoded.copy(Bitmap.Config.ARGB_8888, false).also { decoded.recycle() }
        // A camera photo is often stored sideways with its turn noted in EXIF.
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull()
        // Mirrored ones too: turned, then flipped left to right.
        val turn = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> turn.setRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> turn.setRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> turn.setRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> turn.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> turn.apply { setRotate(180f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSPOSE -> turn.apply { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> turn.apply { setRotate(270f); postScale(-1f, 1f) }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "ReceiptOcr"
        const val MAX_SIDE = 2048
        const val LANGUAGE = "eng"
    }
}
