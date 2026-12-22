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
    companion object { const val EXTRA_AUTO = "auto" }
    private val auto get() = intent?.getBooleanExtra(EXTRA_AUTO, false) == true
    private val scope = CoroutineScope(Dispatchers.Main)
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Текст із «Поділитися» є одразу, а буфер можна читати лише коли вікно отримає фокус
        if (intent?.action == Intent.ACTION_SEND) {
            started = true
            if (intent.type?.startsWith("image/") == true) {
                val uri = if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java) else ("DEPRECATION") intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
                return deliverImage(uri)
            }
            deliver(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || started) return
        started = true
        val text = clipboardText()
        if (text.isBlank()) {
            val clip = getSystemService(android.content.ClipboardManager::class.java).primaryClip
            val uri = clip?.getItemAt(0)?.uri
            if (uri != null && (0 until (clip.description?.mimeTypeCount ?: 0)).any { clip.description.getMimeType(it).startsWith("image/") }) return deliverImage(uri)
        }
        deliver(text)
    }

    private fun deliver(text: String) {
        if (auto && (text.isBlank() || text == ClipSync.last || !PcBridge.isReady.value)) return done("")
        if (text.isBlank()) return done("У буфері немає тексту")
        scope.launch {
            if (!PcBridge.isReady.value) {
                if (PcStore(this@ClipSendActivity).load() == null) return@launch done("Спершу додайте комп'ютер")
                PcBridge.connect(this@ClipSendActivity)
            }
            val ready = withTimeoutOrNull(10_000) { PcBridge.isReady.first { it } }
            if (ready == null) return@launch done("Комп'ютер не підключено")
            ClipSync.last = text
            // Посилання відкривається на комп'ютері, решта тексту лягає в його буфер
            if (Regex("^https?://\\S+$").matches(text.trim())) PcBridge.sendUrl(text.trim()) else PcBridge.sendClipboard(text)
            done("Буфер надіслано на комп'ютер")
        }
    }

    private fun deliverImage(uri: android.net.Uri?) {
        if (uri == null) return done("У буфері немає картинки")
        if (auto && (uri.toString() == ClipSync.last || !PcBridge.isReady.value)) return done("")
        scope.launch {
            if (!PcBridge.isReady.value) {
                if (PcStore(this@ClipSendActivity).load() == null) return@launch done("Спершу додайте комп'ютер")
                PcBridge.connect(this@ClipSendActivity)
            }
            val ready = withTimeoutOrNull(10_000) { PcBridge.isReady.first { it } }
            if (ready == null) return@launch done("Комп'ютер не підключено")
            ClipSync.last = uri.toString()
            PcBridge.sendClipImage(uri)
            done("Картинку надіслано на комп'ютер")
        }
    }

    private fun done(message: String) {
        if (message.isNotEmpty() && !auto) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        // Надсилання живе у зʼєднанні, тому вікну можна зникнути одразу
        scope.cancel()
        super.onDestroy()
    }
}
