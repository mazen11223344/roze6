package app.rose

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.random.Random

/**
 * صوت روز: سلسلة سحابية (Orpheus ← مزود مخصص ← جوجل المجاني) ثم صوت الهاتف المحلي كاحتياط أخير.
 * كل الأصوات تمر بنفس مسار التشغيل فتتطابق حركة الفم مع الصوت الفعلي.
 */
class Speaker(private val ctx: Context, private val face: FaceView) {
    data class Seg(val emotion: Emotion, val text: String)

    private var tts: TextToSpeech? = null
    @Volatile private var ttsDone = false
    @Volatile private var ttsReady = false
    @Volatile private var pending: CancellableContinuation<Unit>? = null
    @Volatile private var synthCont: CancellableContinuation<Boolean>? = null
    private var warnedNoTts = false
    private var lastToast = 0L
    private val ui = Handler(Looper.getMainLooper())

    private fun toast(s: String) { ui.post { Toast.makeText(ctx, s, Toast.LENGTH_LONG).show() } }

    init {
        tts = TextToSpeech(ctx) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale(Prefs.str("tts_lang", "ar").ifBlank { "ar" }))
                ttsReady = r != null && r >= TextToSpeech.LANG_AVAILABLE
                tts?.setSpeechRate(0.95f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { finish(true) }
                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(id: String?) { finish(false) }
                })
            }
            ttsDone = true
        }
    }

    private fun finish(ok: Boolean) {
        synthCont?.let { synthCont = null; if (it.isActive) it.resume(ok) }
        pending?.let { pending = null; if (it.isActive) it.resume(Unit) }
    }

    suspend fun speak(segs: List<Seg>, cloud: Boolean) {
        val chunks = segs.flatMap { s -> split(s.text).map { s.emotion to it } }
        val useCloud = cloud && Prefs.bool("voice_cloud", true)
        try {
            if (useCloud) coroutineScope {
                val ch = Channel<Triple<Emotion, String, ByteArray?>>(1)
                launch(Dispatchers.IO) {
                    try {
                        for ((e, t) in chunks) {
                            val wav = TtsCloud.synth(t)
                            if (wav == null && TtsCloud.lastError.isNotBlank() && System.currentTimeMillis() - lastToast > 60_000) {
                                lastToast = System.currentTimeMillis()
                                toast("الصوت السحابي غير متاح، تم التحويل لصوت الهاتف:\n${TtsCloud.lastError}")
                            }
                            ch.send(Triple(e, t, wav))
                        }
                    } finally { ch.close() }
                }
                for ((e, t, wav) in ch) {
                    face.setEmotion(e)
                    if (wav == null || !playWav(wav)) playLocal(t)
                }
            } else {
                for ((e, t) in chunks) { face.setEmotion(e); playLocal(t) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            toast("خطأ في تشغيل الصوت: ${e.message}")
        } finally {
            face.setMode(Mode.IDLE); face.setEmotion(Emotion.NEUTRAL)
        }
    }

    private suspend fun playWav(wav: ByteArray): Boolean {
        face.setMode(Mode.SPEAKING)
        return VoiceManager.play(wav, Quiet.volume()) { face.setMouthLevel(it) }
    }

    private suspend fun playLocal(text: String) {
        var w = 0
        while (!ttsDone && w < 30) { delay(50); w++ }
        face.setMode(Mode.SPEAKING)
        if (!ttsReady) {
            if (!warnedNoTts) {
                warnedNoTts = true
                toast("صوت الهاتف العربي غير مثبت. من إعدادات روز اضغط «إعدادات صوت الهاتف» وثبّت اللغة العربية، أو فعّل صوت جوجل المجاني.")
            }
            speakFallback(text); return
        }
        val wav = synthLocal(text)
        if (wav != null && VoiceManager.play(wav, Quiet.volume()) { face.setMouthLevel(it) }) return
        speakFallback(text)
    }

    private suspend fun synthLocal(text: String): ByteArray? {
        val f = File(ctx.cacheDir, "tts_${System.nanoTime()}.wav")
        return try {
            val ok = suspendCancellableCoroutine<Boolean> { c ->
                synthCont = c
                c.invokeOnCancellation { tts?.stop() }
                val r = tts?.synthesizeToFile(text, Bundle(), f, "s${System.nanoTime()}")
                if (r != TextToSpeech.SUCCESS) { synthCont = null; if (c.isActive) c.resume(false) }
            }
            if (ok && f.exists() && f.length() > 44) f.readBytes() else null
        } catch (e: Exception) { null } finally { f.delete() }
    }

    private suspend fun speakFallback(text: String) = coroutineScope {
        val wob = launch { while (true) { face.setMouthLevel(.25f + Random.nextFloat() * .6f); delay(110) } }
        try {
            if (ttsReady) {
                suspendCancellableCoroutine<Unit> { c ->
                    pending = c
                    c.invokeOnCancellation { tts?.stop() }
                    val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Quiet.volume()) }
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "u${System.nanoTime()}")
                }
            } else delay((text.length * 60L).coerceIn(600L, 8000L))
        } finally { wob.cancel() }
    }

    private fun split(t: String): List<String> {
        val parts = t.split(Regex("(?<=[.!?؟،,\n])")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>(); var cur = ""
        for (p in parts) {
            if (cur.isNotEmpty() && cur.length + p.length > 140) { out += cur; cur = p }
            else cur = if (cur.isEmpty()) p else "$cur $p"
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    fun shutdown() { tts?.stop(); tts?.shutdown() }
}
