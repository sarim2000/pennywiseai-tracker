package com.pennywiseai.tracker.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.pennywiseai.tracker.data.receipt.ReceiptExtractor
import com.pennywiseai.tracker.data.receipt.ReceiptTextRecognizer
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

/**
 * Debug-only (never in release builds): reads a receipt image with the build's real OCR
 * and logs the text lines and what [ReceiptExtractor] reads from them, so recognition
 * can be checked on made-up receipts without tapping through the form. That's OCR and
 * extraction only: the Add form also checks the currency against its own and matches
 * past merchants, which the probe doesn't. Synthetic images
 * only: this logs the receipt's text, which the app itself never does. Guarded by
 * android.permission.DUMP like the other probes. The image must be in the app's cache:
 *   adb exec-in run-as <pkg> sh -c 'cat > cache/receipt.jpg' < receipt.jpg
 *   adb shell am broadcast -n <pkg>/com.pennywiseai.tracker.debug.ReceiptOcrProbeReceiver \
 *       --es file receipt.jpg [--es currency USD] [--es today 2026-03-20]
 *   adb logcat -s ReceiptOcrProbe
 */
class ReceiptOcrProbeReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Access {
        fun receiptTextRecognizer(): ReceiptTextRecognizer
    }

    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra("file") ?: return
        val currency = intent.getStringExtra("currency")
        val todayArg = intent.getStringExtra("today")
        val today = if (todayArg == null) LocalDate.now() else runCatching { LocalDate.parse(todayArg) }.getOrNull()
        if (today == null) {
            Log.w(TAG, "Not a date: $todayArg")
            return
        }
        // Only a file in the cache: the probe logs what it reads.
        val cache = context.cacheDir.canonicalFile
        val file = File(cache, name).canonicalFile
        if (!file.startsWith(cache)) {
            Log.w(TAG, "Not in the cache: $name")
            return
        }
        val recognizer = EntryPointAccessors.fromApplication(context.applicationContext, Access::class.java).receiptTextRecognizer()
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val started = System.currentTimeMillis()
                val lines = recognizer.recognize(Uri.fromFile(file))
                Log.i(TAG, "$name: ${lines?.size ?: "no"} lines in ${System.currentTimeMillis() - started} ms")
                lines?.forEach { Log.i(TAG, "$name | $it") }
                val scan = lines?.let { ReceiptExtractor.extract(it, today = today, currency = currency) }
                Log.i(TAG, "$name => amount=${scan?.amount} currencies=${scan?.currencies} date=${scan?.date} merchant=${scan?.merchant}")
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "ReceiptOcrProbe"
    }
}
