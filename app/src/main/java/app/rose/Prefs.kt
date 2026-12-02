package app.rose

import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar

object Defaults {
    const val CHAT_MODEL = "openai/gpt-oss-120b"
    const val VISION_MODEL = "qwen/qwen3.8-27b"
    const val STT_MODEL = "whisper-large-v3-turbo"
    const val TTS_MODEL = "canopylabs/orpheus-arabic-saudi"
    const val TTS_VOICE = "noura"
    const val SEARCH_MODEL = "openai/gpt-oss-120b"
    const val LLAMA_MODEL = "llama-3.3-70b-versatile"
    const val FALLBACK_MODEL = "openai/gpt-oss-120b"
    val MODEL_KEYS = arrayOf("model_chat", "model_vision", "model_stt", "model_tts", "tts_voice", "model_search")
}

/** كل الإعدادات محفوظة محلياً في SharedPreferences وتُقرأ مباشرة وقت الاستخدام. */
object Prefs {
    lateinit var app: Context
        private set
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        app = c.applicationContext
        sp = app.getSharedPreferences("rose_settings", Context.MODE_PRIVATE)
    }

    fun str(k: String, d: String = ""): String = sp.getString(k, d) ?: d
    fun bool(k: String, d: Boolean): Boolean = sp.getBoolean(k, d)
    fun int(k: String, d: Int): Int = sp.getInt(k, d)
    fun putStr(k: String, v: String) { sp.edit().putString(k, v).apply() }
    fun putBool(k: String, v: Boolean) { sp.edit().putBoolean(k, v).apply() }
    fun putInt(k: String, v: Int) { sp.edit().putInt(k, v).apply() }
    fun remove(vararg ks: String) { val e = sp.edit(); ks.forEach { e.remove(it) }; e.apply() }

    private fun mainKey(): String = str("key_main").trim().ifEmpty { BuildConfig.GROQ_API_KEY }
    private fun key(task: String): String = str("key_$task").trim().ifEmpty { mainKey() }
    fun listenMode(): String = str("listen_mode", "wake")   // ptt | wake | auto
    fun modelsCache(): List<String> = str("models_cache").split(",").filter { it.isNotBlank() }
    fun chatKey() = key("chat")
    fun visionKey() = key("vision")
    fun voiceKey() = key("voice")

    private fun model(k: String, d: String) = str(k, d).trim().ifEmpty { d }
    fun chatModel() = model("model_chat", Defaults.CHAT_MODEL)
    fun visionModel() = model("model_vision", Defaults.VISION_MODEL)
    fun sttModel() = model("model_stt", Defaults.STT_MODEL)
    fun ttsModel() = model("model_tts", Defaults.TTS_MODEL)
    fun ttsVoice() = model("tts_voice", Defaults.TTS_VOICE)
    fun searchModel() = model("model_search", Defaults.SEARCH_MODEL)
}

/** الوضع الهادئ/الليلي: تخفيف الصوت والسطوع حسب الوقت أو يدوياً. */
object Quiet {
    private fun nowMin(): Int { val c = Calendar.getInstance(); return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE) }

    fun active(): Boolean = when (Prefs.str("quiet_mode", "auto")) {
        "on" -> true
        "off" -> false
        else -> {
            val s = Prefs.int("quiet_start", 23 * 60); val e = Prefs.int("quiet_end", 7 * 60); val n = nowMin()
            if (s <= e) n in s until e else (n >= s || n < e)
        }
    }

    fun volume(): Float = if (active()) Prefs.int("quiet_volume", 30).coerceIn(0, 100) / 100f else 1f

    /** -1f = سطوع النظام الافتراضي */
    fun brightness(): Float = if (active()) (Prefs.int("quiet_brightness", 5).coerceIn(1, 100) / 100f) else -1f
}

/** أرقام بالحروف العربية لتُنطق بشكل سليم. */
object Ar {
    private val u = listOf("صفر", "واحد", "اثنان", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة", "عشرة",
        "أحد عشر", "اثنا عشر", "ثلاثة عشر", "أربعة عشر", "خمسة عشر", "ستة عشر", "سبعة عشر", "ثمانية عشر", "تسعة عشر")
    private val t = listOf("", "", "عشرون", "ثلاثون", "أربعون", "خمسون", "ستون", "سبعون", "ثمانون", "تسعون")

    fun num(n: Int): String = when {
        n < 0 -> n.toString()
        n < 20 -> u[n]
        n < 100 -> if (n % 10 == 0) t[n / 10] else u[n % 10] + " و" + t[n / 10]
        n == 100 -> "مئة"
        else -> n.toString()
    }

    fun duration(s: Long): String {
        val m = s / 60
        return when {
            s < 60 -> "بعد ${num(s.toInt())} ثانية"
            m < 60 -> "بعد ${num(m.toInt())} دقيقة"
            else -> { val h = m / 60; val r = m % 60; "بعد ${num(h.toInt())} ساعة" + if (r > 0) " و${num(r.toInt())} دقيقة" else "" }
        }
    }
}
