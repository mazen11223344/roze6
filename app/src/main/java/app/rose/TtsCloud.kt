package app.rose

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File

/** سلسلة الأصوات السحابية: المزود المختار ثم البدائل. إذا فشلت كلها يُستخدم صوت الهاتف. */
object TtsCloud {
    @Volatile var lastError = ""
    private val blocked = HashMap<String, Long>()

    fun reset() { blocked.clear() }

    fun synth(text: String): ByteArray? {
        val p = Prefs.str("tts_provider", "groq")
        val order = when (p) { "custom" -> listOf("custom", "groq", "google"); "google" -> listOf("google"); else -> listOf("groq", "google") }
        val errs = mutableListOf<String>()
        for (n in order) {
            if (n == "google" && p != "google" && !Prefs.bool("tts_google", true)) continue
            if (System.currentTimeMillis() < (blocked[n] ?: 0L)) continue
            try {
                val wav: ByteArray? = when (n) {
                    "groq" -> GroqClient.speechOrThrow(text)
                    "custom" -> GroqClient.speechCustom(text)
                    else -> Mp3.toWav(GroqClient.googleTts(text))
                }
                if (wav != null) { lastError = ""; return wav }
            } catch (e: Exception) {
                errs += "$n: ${e.message}"
                blocked[n] = System.currentTimeMillis() + (if (e is GroqClient.HttpError) 10 * 60_000L else 60_000L)
            }
        }
        lastError = errs.joinToString("\n")
        return null
    }
}

/** فك ضغط MP3 إلى WAV (PCM16) عبر MediaCodec */
object Mp3 {
    fun toWav(mp3: ByteArray): ByteArray? {
        val f = File.createTempFile("tts", ".mp3", Prefs.app.cacheDir)
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            f.writeBytes(mp3)
            ex.setDataSource(f.absolutePath)
            val fmt = ex.getTrackFormat(0)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            ex.selectTrack(0)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0); codec.start()
            val out = ByteArrayOutputStream(); val info = MediaCodec.BufferInfo()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var sawIn = false; var sawOut = false; var guard = 0
            while (!sawOut && guard++ < 5000) {
                if (!sawIn) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); sawIn = true }
                        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!
                    val arr = ByteArray(info.size); b.get(arr); b.clear()
                    out.write(arr); codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOut = true
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
            return if (out.size() > 0) Wav.encode(out.toByteArray(), rate, ch) else null
        } finally {
            try { codec?.stop(); codec?.release() } catch (e: Exception) { }
            ex.release(); f.delete()
        }
    }
}
