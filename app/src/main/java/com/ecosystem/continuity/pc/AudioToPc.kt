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
                .setBufferSizeInBytes(frame * 4).build()
        } catch (e: Exception) {
            AudioToPc.problem.value = "Android не дав захопити звук"
            stopSelf(); return
        }
        var announced: PcChannel? = null
        val buffer = ByteArray(frame)
        try {
            record.startRecording()
            while (running) {
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) continue
                val channel = PcBridge.audioChannel()
                if (channel == null) { announced = null; Thread.sleep(200); continue }
                try {
                    if (channel !== announced) {
                        channel.write(PcMessage(PcMessageType.AUDIO_START, text = "pcm16;$rate;2"))
                        announced = channel
                    }
                    channel.writeChunk(PcMessageType.AUDIO_STREAM_ID, buffer, n)
                } catch (e: IOException) {
                    announced = null
                }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            runCatching { PcBridge.audioChannel()?.write(PcMessage(PcMessageType.AUDIO_STOP)) }
        }
    }

    override fun onDestroy() {
        running = false
        thread?.join(500)
        projection?.stop()
        AudioToPc.active.value = false
        super.onDestroy()
    }
}
