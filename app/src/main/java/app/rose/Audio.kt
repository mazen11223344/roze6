package app.rose

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.math.sqrt

object Wav {
    class Info(val rate: Int, val ch: Int, val bits: Int, val off: Int, val len: Int)

    fun encode(pcm: ByteArray, rate: Int = 16000, ch: Int = 1): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + pcm.size); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(ch.toShort())
        b.putInt(rate); b.putInt(rate * 2 * ch); b.putShort((2 * ch).toShort()); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(pcm.size); b.put(pcm)
        return b.array()
    }

    /** رفع مستوى الصوت الخافت (حتى 8 أضعاف) دون تشويه، ليفهم Whisper الكلام العادي */
    fun normalize(pcm: ByteArray): ByteArray {
        val n = pcm.size / 2
        if (n == 0) return pcm
        val s = ShortArray(n) { ((pcm[2 * it].toInt() and 0xFF) or (pcm[2 * it + 1].toInt() shl 8)).toShort() }
        var peak = 1; var sum = 0.0
        for (v in s) { val a = kotlin.math.abs(v.toInt()); if (a > peak) peak = a; sum += v.toDouble() * v }
        val rms = sqrt(sum / n)
        var g = (2500.0 / maxOf(rms, 1.0)).coerceIn(1.0, 8.0)
        if (peak * g > 30000) g = 30000.0 / peak
        if (g < 1.05) return pcm
        val out = ByteArray(pcm.size)
        for (i in 0 until n) { val v = (s[i] * g).toInt().coerceIn(-32768, 32767); out[2 * i] = v.toByte(); out[2 * i + 1] = (v shr 8).toByte() }
        return out
    }

    fun parse(b: ByteArray): Info? {
        if (b.size < 44) return null
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        var p = 12; var rate = 24000; var ch = 1; var bits = 16
        while (p + 8 <= b.size) {
            val id = String(b, p, 4, Charsets.US_ASCII)
            val sz = bb.getInt(p + 4)
            if (id == "fmt ") {
                ch = bb.getShort(p + 10).toInt(); rate = bb.getInt(p + 12); bits = bb.getShort(p + 22).toInt()
            }
            if (id == "data") {
                val len = if (sz <= 0 || p + 8 + sz > b.size) b.size - (p + 8) else sz
                return Info(rate, ch, bits, p + 8, len)
            }
            if (sz < 0) return null
            p += 8 + sz + (sz and 1)
        }
        return null
    }
}

/** "أذن" روز: تسجيل مع كشف الكلام (VAD) للوضع الأونلاين، وSpeechRecognizer للأوفلاين. */
class Ears(private val ctx: Context, private val face: FaceView) {

    /** يسجل جملة واحدة. patienceMs=null يعني انتظر للأبد (وضع الاستماع التلقائي). */
    suspend fun record(patienceMs: Long?): ByteArray? = withContext(Dispatchers.IO) {
        val rate = 16000; val frame = 320   // 20ms
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, frame * 2 * 10))
        } catch (e: Exception) { return@withContext null }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return@withContext null }

        val buf = ShortArray(frame)
        val pre = ArrayDeque<ByteArray>()
        val out = ByteArrayOutputStream()
        var noise = 0f; var calib = 0
        var speaking = false; var loud = 0; var quiet = 0
        val t0 = System.currentTimeMillis()
        try {
            rec.startRecording()
            while (isActive) {
                val n = rec.read(buf, 0, frame)
                if (n < 0) break
                if (n == 0) continue
                var s = 0.0
                for (i in 0 until n) s += buf[i] * buf[i].toDouble()
                val rms = sqrt(s / n).toFloat()
                face.setMicLevel(rms / 5000f)
                val bytes = ByteArray(n * 2)
                for (i in 0 until n) {
                    bytes[2 * i] = buf[i].toByte()
                    bytes[2 * i + 1] = (buf[i].toInt() shr 8).toByte()
                }
                if (calib < 15) { noise += rms / 15f; calib++; continue }   // معايرة الضجيج 300ms
                val thr = maxOf(minOf(noise, 1500f) * 2.4f, 330f)
                if (!speaking) {
                    noise = noise * 0.98f + rms * 0.02f
                    pre.addLast(bytes); if (pre.size > 20) pre.removeFirst()
                    loud = if (rms > thr) loud + 1 else 0
                    if (loud >= 4) { speaking = true; pre.forEach { out.write(it) }; pre.clear() }
                    else if (patienceMs != null && System.currentTimeMillis() - t0 > patienceMs) return@withContext null
                } else {
                    out.write(bytes)
                    quiet = if (rms > thr * 0.6f) 0 else quiet + 1
                    if (quiet >= 35 || out.size() > 16000 * 2 * 20) break   // 0.8 ثانية صمت أو 20 ثانية
                }
            }
        } finally {
            try { rec.stop() } catch (e: Exception) { }
            rec.release()
            face.setMicLevel(0f)
        }
        if (speaking && out.size() > 16000) out.toByteArray() else null
    }

    /** اضغط وتحدث: يسجل طالما الزر مضغوط، وعند رفع الإصبع يعيد المقطع فوراً. */
    suspend fun recordHold(isHeld: () -> Boolean): ByteArray? = withContext(Dispatchers.IO) {
        val rate = 16000; val frame = 320
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, frame * 2 * 10))
        } catch (e: Exception) { return@withContext null }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return@withContext null }
        val buf = ShortArray(frame)
        val out = ByteArrayOutputStream()
        try {
            rec.startRecording()
            while (isActive && isHeld() && out.size() < 16000 * 2 * 30) {
                val n = rec.read(buf, 0, frame)
                if (n < 0) break
                if (n == 0) continue
                var s = 0.0
                for (i in 0 until n) s += buf[i] * buf[i].toDouble()
                face.setMicLevel(sqrt(s / n).toFloat() / 5000f)
                val bytes = ByteArray(n * 2)
                for (i in 0 until n) { bytes[2 * i] = buf[i].toByte(); bytes[2 * i + 1] = (buf[i].toInt() shr 8).toByte() }
                out.write(bytes)
            }
        } finally {
            try { rec.stop() } catch (e: Exception) { }
            rec.release(); face.setMicLevel(0f)
        }
        if (out.size() > 16000) out.toByteArray() else null   // أقل من نصف ثانية = لمسة عابرة
    }

    /** وضع بدون إنترنت: التعرف المحلي من خدمات جوجل (يحتاج حزمة اللغة العربية دون اتصال). */
    suspend fun offline(preferOffline: Boolean = true): String? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<String?> { c ->
            if (!SpeechRecognizer.isRecognitionAvailable(ctx)) { c.resume(null); return@suspendCancellableCoroutine }
            val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
            fun done(v: String?) {
                try { sr.destroy() } catch (e: Exception) { }
                if (c.isActive) c.resume(v)
            }
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onResults(r: Bundle?) {
                    done(r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
                }
                override fun onError(e: Int) { done(null) }
                override fun onRmsChanged(v: Float) { face.setMicLevel((v + 2f) / 12f) }
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(p: Bundle?) {}
                override fun onEvent(t: Int, p: Bundle?) {}
            })
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.str("stt_lang", "ar").ifBlank { "ar" })
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            sr.startListening(i)
            c.invokeOnCancellation {
                Handler(Looper.getMainLooper()).post { try { sr.destroy() } catch (e: Exception) { } }
            }
        }
    }
}
