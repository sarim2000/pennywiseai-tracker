package com.pennywiseai.tracker.data.receipt

import android.net.Uri

/**
 * Reads the text on a receipt photo, on the device. Both standard and F-Droid builds
 * bind Tesseract with its bundled English model in `src/main/assets/tessdata`.
 */
interface ReceiptTextRecognizer {
    val isAvailable: Boolean

    /** The photo's text lines, top to bottom; null when it can't be read or OCR isn't available. */
    suspend fun recognize(uri: Uri): List<String>?
}
