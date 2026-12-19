package com.ecosystem.continuity.pc

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.ecosystem.continuity.ui.clipboardText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Невидиме вікно: бере текст і шле його у буфер комп'ютера.
 * Android 10+ віддає буфер лише вікну, що зараз на екрані, тому плитка відкриває саме його на мить.
 * Те саме вікно приймає «Поділитися» → «Комп'ютер».
 */
class ClipSendActivity : ComponentActivity() {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Текст із «Поділитися» є одразу, а буфер можна читати лише коли вікно отримає фокус
        if (intent?.action == Intent.ACTION_SEND) {
            started = true
            deliver(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || started) return
        started = true
        deliver(clipboardText())
    }

    private fun deliver(text: String) {
        if (text.isBlank()) return done("У буфері немає тексту")
        scope.launch {
            if (!PcBridge.isReady.value) {
                if (PcStore(this@ClipSendActivity).load() == null) return@launch done("Спершу додайте комп'ютер")
                PcBridge.connect(this@ClipSendActivity)
            }
            val ready = withTimeoutOrNull(10_000) { PcBridge.isReady.first { it } }
            if (ready == null) return@launch done("Комп'ютер не підключено")
            PcBridge.sendClipboard(text)
            done("Буфер надіслано на комп'ютер")
        }
    }

    private fun done(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        // Надсилання живе у зʼєднанні, тому вікну можна зникнути одразу
        scope.cancel()
        super.onDestroy()
    }
}
