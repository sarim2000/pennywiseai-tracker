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
 * and logs the text lines and what the Add form would fill from them, so recognition
 * can be checked on made-up receipts without tapping through the form. Synthetic images
 * only: this logs the receipt's text, which the app itself never does. Guarded by
 * android.permission.DUMP like the other probes. The image must be in the app's own
 * storage, e.g. its cache:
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
        val today = intent.getStringExtra("today")?.let(LocalDate::parse) ?: LocalDate.now()
        val recognizer = EntryPointAccessors.fromApplication(context.applicationContext, Access::class.java).receiptTextRecognizer()
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val started = System.currentTimeMillis()
                val lines = recognizer.recognize(Uri.fromFile(File(context.cacheDir, name)))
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
