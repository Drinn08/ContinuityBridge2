package com.ecosystem.continuity.pc

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import com.ecosystem.continuity.core.BridgeNotifications
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException

/** Стан перемикача «Звук на комп'ютер». */
object AudioToPc {
    val active = MutableStateFlow(false)
    val problem = MutableStateFlow("")

    /** Повертає гучність, яку мав планшет до вимкнення звуку. */
    fun restoreVolume(context: Context) {
        val prefs = context.getSharedPreferences("audio", Context.MODE_PRIVATE)
        if (!prefs.contains("volume")) return
        val am = context.getSystemService(android.media.AudioManager::class.java)
        runCatching { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, prefs.getInt("volume", 0), 0) }
        prefs.edit().remove("volume").apply()
    }

    fun projectionIntent(context: Context): Intent =
        context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()

    fun start(context: Context, resultCode: Int, data: Intent) {
        context.startForegroundService(
            Intent(context, AudioToPcService::class.java)
                .putExtra("code", resultCode).putExtra("data", data)
        )
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, AudioToPcService::class.java))
    }
}

/**
 * Захоплює звук, що грає на планшеті (YouTube, музика, ігри), і шле його на комп'ютер
 * через уже встановлене захищене з'єднання. Програми, що забороняють захоплення, лишаються тихими.
 */
class AudioToPcService : Service() {
    private var projection: MediaProjection? = null
    private var thread: Thread? = null
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        val notification: Notification = BridgeNotifications(this, 4, "Звук на комп'ютер")
            .buildStatus("Звук планшета грає на комп'ютері", emptyList())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(4, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(4, notification)

        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, null)
        muteTablet()
        running = true
        AudioToPc.problem.value = ""
        AudioToPc.active.value = true
        thread = Thread({ capture(mp) }, "audio-to-pc").also { it.start() }
        return START_NOT_STICKY
    }

    private fun capture(mp: MediaProjection) {
        val rate = 48000
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val config = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val frame = rate * 4 / 50 // 20 мс: затримка мала, а пакетів небагато
        val record = try {
            @Suppress("MissingPermission")
            AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(config)
                .setBufferSizeInBytes(frame * 10).build()
        } catch (e: Exception) {
            AudioToPc.problem.value = "Android не дав захопити звук"
            stopSelf(); return
        }
        // Захоплення і відправка в різних потоках: повільна мережа не має переповнювати буфер запису
        val queue = java.util.concurrent.ArrayBlockingQueue<ByteArray>(100) // до 2 с
        val sender = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            var announced: PcChannel? = null
            try {
                while (running || queue.isNotEmpty()) {
                    val chunk = queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    val channel = if (PcBridge.route.value == "через інтернет") null else PcBridge.audioChannel()
                    if (channel == null) {
                        if (announced != null) { announced = null; AudioToPc.restoreVolume(this) }
                        continue
                    }
                    if (announced == null && running) muteTablet()
                    try {
                        if (channel !== announced) {
                            channel.write(PcMessage(PcMessageType.AUDIO_START, text = "pcm16;$rate;2"))
                            announced = channel
                            queue.clear() // старе не відтворюємо: не копимо затримку
                        }
                        channel.writeChunk(PcMessageType.AUDIO_STREAM_ID, chunk, chunk.size)
                    } catch (e: IOException) {
                        announced = null
                    }
                }
            } catch (e: InterruptedException) {
            }
        }, "audio-send").also { it.start() }
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buffer = ByteArray(frame)
        try {
            record.startRecording()
            while (running) {
                // Читаємо рівно кадр: короткі читання дали б непарні шматки
                var got = 0
                while (got < frame && running) {
                    val n = record.read(buffer, got, frame - got)
                    if (n < 0) { running = false; break }
                    got += n
                }
                if (got < frame) break
                // Якщо мережа відстає на 2 с, викидаємо найстаріше
                if (!queue.offer(buffer.copyOf())) { queue.poll(); queue.offer(buffer.copyOf()) }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            sender.interrupt()
            runCatching { PcBridge.audioChannel()?.write(PcMessage(PcMessageType.AUDIO_STOP)) }
        }
    }

    /** Планшет мовчить, поки звук на ПК. Попередню гучність пам'ятаємо і на випадок збою застосунку. */
    private fun muteTablet() {
        val am = getSystemService(android.media.AudioManager::class.java)
        val prefs = getSharedPreferences("audio", Context.MODE_PRIVATE)
        val current = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        // Нуль не запам'ятовуємо: це або вже заглушений звук, або залишок збою
        if (!prefs.contains("volume") && current > 0) {
            prefs.edit().putInt("volume", current).apply()
        }
        runCatching { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0) }
    }

    override fun onDestroy() {
        running = false
        thread?.join(1000)
        AudioToPc.restoreVolume(this)
        projection?.stop()
        AudioToPc.active.value = false
        super.onDestroy()
    }
}
