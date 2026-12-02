package app.rose

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.sqrt

/**
 * تشغيل WAV مع مزامنة دقيقة للفم: مستوى كل 20ms يُحسب مسبقاً، ثم يُقرأ حسب موضع التشغيل الفعلي
 * في AudioTrack (وليس حسب ما كُتب في الذاكرة)، فيبدأ الفم مع الصوت وينتهي معه تماماً.
 */
object VoiceManager {
    val VOICES = listOf("noura", "lulwa", "fahad", "abdullah")
    const val SAMPLE = "أهلاً بك، أنا روز مساعدتك الذكية."
    private const val LATENCY_MS = 40   // تأخير مخرج الصوت في العتاد

    suspend fun play(wav: ByteArray, volume: Float, onLevel: ((Float) -> Unit)? = null): Boolean =
        withContext(Dispatchers.IO) {
            val info = Wav.parse(wav) ?: return@withContext false
            if (info.bits != 16) return@withContext false
            val mask = if (info.ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val minBuf = AudioTrack.getMinBufferSize(info.rate, mask, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(info.rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build())
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM).build()
            track.setVolume(volume)

            // مستوى الصوت لكل إطار 20ms
            val frameBytes = info.rate * info.ch * 2 / 50
            val nFrames = (info.len + frameBytes - 1) / frameBytes
            val levels = FloatArray(nFrames) { f ->
                val a = info.off + f * frameBytes; val b = min(a + frameBytes, info.off + info.len)
                var s = 0.0; var cnt = 0; var i = a
                while (i + 1 < b) { val v = (wav[i].toInt() and 0xFF) or (wav[i + 1].toInt() shl 8); s += v.toDouble() * v; cnt++; i += 2 }
                if (cnt == 0) 0f else min(1f, (sqrt(s / cnt) / 32768.0 * 7.0).toFloat())
            }
            val total = info.len / (info.ch * 2)
            try {
                track.play()
                coroutineScope {
                    val meter = launch {
                        while (isActive) {
                            val ms = track.playbackHeadPosition.toLong() * 1000 / info.rate - LATENCY_MS
                            val idx = (ms / 20).toInt()
                            if (idx >= nFrames) break
                            onLevel?.invoke(if (idx < 0) 0f else levels[idx])
                            delay(10)
                        }
                    }
                    var p = info.off
                    val end = info.off + info.len
                    while (p < end && isActive) {
                        val n = min(frameBytes * 5, end - p)
                        track.write(wav, p, n)
                        p += n
                    }
                    val deadline = System.currentTimeMillis() + total * 1000L / info.rate + 2000
                    while (isActive && track.playbackHeadPosition < total && System.currentTimeMillis() < deadline) delay(15)
                    meter.cancel()
                }
                onLevel?.invoke(0f)
                true
            } finally {
                onLevel?.invoke(0f)
                try { track.pause(); track.flush() } catch (e: Exception) { }
                track.release()
            }
        }
}
