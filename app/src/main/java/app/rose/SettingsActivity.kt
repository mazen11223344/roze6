package app.rose

import android.content.Context
import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.app.admin.DevicePolicyManager
import android.media.AudioManager
import android.net.Uri
import androidx.appcompat.app.AlertDialog
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/** لوحة الإعدادات: تُفتح فقط من أيقونة التطبيق في قائمة التطبيقات، ولا تظهر أبداً على وجه روز. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var box: LinearLayout
    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * dp).toInt()
    private val FULL = LinearLayout.LayoutParams(-1, -2)

    private var keyStatus = ""
    private var tts: TextToSpeech? = null
    private var ttsOk = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(18), px(18), px(18), px(40)) }
        val sv = ScrollView(this).apply { addView(box); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        setContentView(sv)
        build()
        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale("ar"))
                ttsOk = r != null && r >= TextToSpeech.LANG_AVAILABLE
            }
        }
        val need = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) ActivityCompat.requestPermissions(this, need.toTypedArray(), 5)
        startForegroundService(Intent(this, RoseService::class.java))
    }

    override fun onDestroy() { tts?.stop(); tts?.shutdown(); super.onDestroy() }

    private fun build() {
        box.removeAllViews()
        text("إعدادات روز", 24f, bold = true)
        button("تشغيل روز الآن") { startActivity(Intent(this, MainActivity::class.java)) }

        section("مفاتيح Groq")
        hint("المفتاح الرئيسي يُستخدم لكل المهام التي لم تحدد لها مفتاحاً خاصاً.")
        field("المفتاح الرئيسي", "key_main", "", secret = true)
        field("مفتاح الدردشة والأوامر والبحث (اختياري)", "key_chat", "", secret = true)
        field("مفتاح الكاميرا/الرؤية (اختياري)", "key_vision", "", secret = true)
        field("مفتاح الصوت STT/TTS (اختياري)", "key_voice", "", secret = true)
        button("فحص المفتاح وجلب النماذج") { testKeys() }
        if (keyStatus.isNotBlank()) hint(keyStatus)

        section("النماذج")
        if (Prefs.modelsCache().isEmpty()) hint("اضغط «فحص المفتاح وجلب النماذج» لتظهر قائمة النماذج المتاحة لمفتاحك للاختيار منها.")
        val chatOk = { id: String -> listOf("whisper", "orpheus", "playai", "guard", "tts").none { id.contains(it) } }
        modelField("نموذج النص والأوامر", "model_chat", Defaults.CHAT_MODEL, chatOk)
        modelField("نموذج الكاميرا (يجب أن يدعم الصور)", "model_vision", Defaults.VISION_MODEL, chatOk)
        modelField("نموذج تحويل الصوت إلى نص (STT)", "model_stt", Defaults.STT_MODEL) { it.contains("whisper") }
        modelField("نموذج النطق الصوتي (TTS)", "model_tts", Defaults.TTS_MODEL) { it.contains("orpheus") || it.contains("playai") || it.contains("tts") }
        modelField("نموذج البحث في الإنترنت", "model_search", Defaults.SEARCH_MODEL, chatOk)
        button("استعادة القيم الافتراضية للنماذج") { Prefs.remove(*Defaults.MODEL_KEYS); build() }

        section("الصوت")
        voiceField()
        hint("إذا ظهر خطأ «requires terms acceptance» فيجب أن يقبل مدير حسابك في Groq شروط نموذج Orpheus مرة واحدة، ثم تعمل التجربة. وحتى ذلك الحين تستخدم روز صوت الهاتف تلقائياً.")
        button("فتح صفحة قبول شروط Orpheus في Groq") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.groq.com/playground?model=canopylabs%2Forpheus-arabic-saudi")))
        }
        button("إعدادات صوت الهاتف (تثبيت اللغة العربية)") {
            try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            catch (e: Exception) { try { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) } catch (e2: Exception) { toast("افتح: الإعدادات ← اللغة والإدخال ← تحويل النص إلى كلام") } }
        }
        button("تجربة صوت الهاتف المحلي") { speakLocal(VoiceManager.SAMPLE); if (!ttsOk) toast("صوت الهاتف العربي غير مثبت بعد") }
        choice("لهجتك (تحسين فهم كلامك)", "stt_dialect", listOf("levant" to "شامية", "gulf" to "خليجية", "egypt" to "مصرية", "maghreb" to "مغاربية", "msa" to "فصحى"), "levant")
        hint("لدقة أعلى في الفهم اختر نموذج whisper-large-v3 في «نموذج تحويل الصوت إلى نص» بدل turbo.")
        choice("محرك التعرف على الكلام", "stt_engine", listOf("groq" to "Groq Whisper (أدق)", "device" to "الهاتف/جوجل (أسرع للأوامر)"), "groq")
        switch("نطق الردود في الشات (الرسائل المكتوبة)", "chat_speak", false)
        field("لغة صوت الهاتف المحلي (ar أو en ...)", "tts_lang", "ar")
        switch("استخدام صوت Groq الطبيعي عند وجود إنترنت", "voice_cloud", true)
        field("لغة التعرف على الكلام (ar أو en ...)", "stt_lang", "ar")

        section("مزود الصوت (النطق)")
        hint("الترتيب: المزود المختار ← بدائله ← صوت الهاتف. أفضل جودة: Orpheus (بعد قبول الشروط) أو مزود OpenAI المخصص مع تعليمات اللهجة.")
        choice("المزود", "tts_provider", listOf("groq" to "Groq Orpheus (سعودي)", "custom" to "مزود مخصص متوافق مع OpenAI", "google" to "صوت جوجل المجاني"), "groq")
        switch("استخدام صوت جوجل المجاني كاحتياط (يحتاج إنترنت فقط)", "tts_google", true)
        field("المزود المخصص: العنوان", "tts_url", "https://api.openai.com/v1/audio/speech")
        field("المزود المخصص: المفتاح", "tts_key", "", secret = true)
        field("المزود المخصص: النموذج", "tts_cmodel", "gpt-4o-mini-tts")
        field("المزود المخصص: الصوت", "tts_cvoice", "coral")
        multiField("المزود المخصص: تعليمات النطق", "tts_instr", "تحدثي بلهجة عربية طبيعية ودافئة وسريعة كصديقة مقربة، بنبرة عفوية وليست رسمية.")
        button("تجربة سلسلة الصوت كاملة (المزود + البدائل)") { fullVoiceTest() }
        button("تشخيص الصوت (لماذا لا أسمع؟)") { diag() }

        section("وضع الاستماع")
        hint("اضغط وتحدث: اضغط مع الاستمرار على الزر وتكلم، وعند رفع إصبعك يُرسل الكلام فوراً.\n" +
            "كلمة التنبيه: روز تستمع في الخلفية وتصدر نغمة خفيفة حين تسمع اسمها.")
        choice("وضع الاستماع", "listen_mode", listOf(
            "ptt" to "اضغط وتحدث (زر الميكروفون)",
            "wake" to "كلمة التنبيه (استماع مستمر)",
            "auto" to "استماع مستمر بدون كلمة تنبيه"), "wake")
        field("كلمة التنبيه", "wake_name", "روز")
        choice("إبقاء الشاشة مضاءة", "keep_mode", listOf("charging" to "فقط أثناء الشحن (يوفر البطارية)", "always" to "دائماً", "never" to "أبداً"), "charging")
        number("إطفاء الشاشة تلقائياً بعد الخمول (دقائق، 0 = معطّل)", "idle_min", 5)
        switch("وضع الجيب: إيقاف روز وإطفاء الشاشة عند تغطية الحساس (الجيب/الجراب المغلق)", "pocket", true)
        number("إغلاق الكاميرا تلقائياً بعد الخمول (ثوانٍ، 0 = تبقى مفتوحة)", "cam_idle", 90)

        section("شخصية روز (البروميت)")
        hint("هذا النص يُرسل كتعليمات نظام مع كل محادثة ويحدد أسلوب روز ولهجتها وطريقة تفاعلها. (قواعد التعابير والأوامر تُضاف تلقائياً.)")
        multiField("بروميت الشخصية", "persona", Config.DEFAULT_PERSONA.trimIndent())
        button("استعادة الشخصية الافتراضية") { Prefs.remove("persona"); build() }

        section("النافذة الدائرية العائمة")
        hint("وجه روز في دائرة صغيرة أسفل منتصف الشاشة فوق التطبيقات الأخرى، تبقى ظاهرة بعد الرد. اضغط مع الاستمرار على الدائرة لتتحدث، و✕ لإخفائها.")
        choice("وضع النافذة", "overlay_mode", listOf("off" to "متوقفة", "call" to "تظهر عند مناداة روز", "always" to "تظهر دائماً خارج روز"), "off")
        button("منح إذن العرض فوق التطبيقات") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        hint(if (Settings.canDrawOverlays(this)) "إذن العرض فوق التطبيقات: ممنوح ✓" else "إذن العرض فوق التطبيقات: غير ممنوح ✗")
        number("حجم النافذة الدائرية (dp، الافتراضي 75)", "overlay_size", 75)
        button("إعادة النافذة لمكانها الافتراضي") { Prefs.remove("ov_x", "ov_y"); toast("تمت الإعادة") }

        section("البطارية والشحن وUSB")
        number("تنبيه أول عند نسبة %", "low1", 20)
        number("تنبيه ثانٍ (حرج) عند نسبة %", "low2", 10)
        switch("إعلان بدء الشحن وفصله", "ann_charge", true)
        switch("إعلان توصيل USB وفصله", "ann_usb", true)
        switch("إعلان اكتمال الشحن", "ann_full", true)

        section("الوضع الهادئ / الليلي")
        hint("في الوضع الهادئ يخفّ الصوت ويقل السطوع، وفي الاستماع المستمر تحتاج روز لسماع اسمها (أو لمسة على الوجه).")
        choice("الوضع", "quiet_mode", listOf("auto" to "تلقائي حسب الوقت", "on" to "مفعّل دائماً", "off" to "متوقف"), "auto")
        time("يبدأ عند", "quiet_start", 23 * 60)
        time("ينتهي عند", "quiet_end", 7 * 60)
        number("مستوى الصوت في الوضع الهادئ %", "quiet_volume", 30)
        number("سطوع الشاشة في الوضع الهادئ %", "quiet_brightness", 5)
        switch("السماح بإعلانات الشحن وUSB في الوضع الهادئ (البطارية الحرجة تُعلن دائماً)", "quiet_events", false)

        section("النظام")
        button("اجعل روز الشاشة الرئيسية") { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        button("صلاحية قراءة الإشعارات") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        button("استثناء روز من توفير البطارية") { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        hint(if (RoseAccess.enabled(this)) "خدمة الوصول: مفعّلة ✓" else "خدمة الوصول: غير مفعّلة ✗ (مطلوبة لإغلاق التطبيقات ورؤية الشاشة وتنفيذ المهام داخل التطبيقات)")
        button("تفعيل خدمة الوصول (التحكم بالشاشة)") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        hint(if (Power.adminActive(this)) "مدير الجهاز: مفعّل ✓" else "مدير الجهاز: غير مفعّل ✗ (يلزم لإطفاء الشاشة فعلياً في وضع الجيب والنوم)")
        button("تفعيل مدير الجهاز (لإطفاء الشاشة)") {
            startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, Power.component(this))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "يسمح لروز بإطفاء الشاشة عند وضع الهاتف في الجيب أو عند قول تصبحين على خير."))
        }
        button("منح كل الأذونات (ميكروفون، كاميرا، جهات اتصال، اتصال)") {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA,
                Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE), 6)
        }
    }

    // ---------- فحص المفتاح وجلب النماذج ----------
    private fun testKeys() {
        toast("جاري فحص المفتاح...")
        lifecycleScope.launch {
            val keys = listOf("الدردشة" to Prefs.chatKey(), "الكاميرا" to Prefs.visionKey(), "الصوت" to Prefs.voiceKey())
            val lines = mutableListOf<String>()
            val seen = mutableMapOf<String, String>()
            var models: List<String>? = null
            for ((n, k) in keys) {
                if (k.isBlank()) { lines += "$n: لا يوجد مفتاح ✗"; continue }
                val res = seen[k] ?: try {
                    val m = withContext(Dispatchers.IO) { GroqClient.listModels(k) }
                    if (models == null) models = m
                    "صالح ✓ (${m.size} نموذج)"
                } catch (e: GroqClient.HttpError) {
                    "مرفوض ✗ (${e.code}: ${e.message})"
                } catch (e: IOException) {
                    "تعذر الاتصال ✗ (${e.message})"
                }
                seen[k] = res
                lines += "$n: $res"
            }
            models?.let { Prefs.putStr("models_cache", it.joinToString(",")) }
            keyStatus = lines.joinToString("\n")
            toast(keyStatus)
            if (models == null) speakLocal("تعذر الاتصال بـ Groq، يرجى التحقق من مفتاح API والإنترنت")
            build()
        }
    }

    // ---------- تجربة الصوت ----------
    private fun previewVoice(voice: String) {
        toast("جاري تجربة الصوت...")
        lifecycleScope.launch {
            try {
                val wav = withContext(Dispatchers.IO) { GroqClient.speechOrThrow(VoiceManager.SAMPLE, voice.ifBlank { Defaults.TTS_VOICE }) }
                TtsCloud.reset()
                if (!VoiceManager.play(wav, 1f)) toast("تعذر تشغيل ملف الصوت")
            } catch (e: IOException) {
                val d = if (e is GroqClient.HttpError) "Groq (${e.code}): ${e.message}" else "تعذر الاتصال: ${e.message}"
                toast(d)
                speakLocal("تعذر الاتصال بـ Groq، يرجى التحقق من مفتاح API والإنترنت")
            }
        }
    }

    private fun fullVoiceTest() {
        toast("جاري تجربة سلسلة الصوت...")
        lifecycleScope.launch {
            TtsCloud.reset()
            val wav = withContext(Dispatchers.IO) { TtsCloud.synth(VoiceManager.SAMPLE) }
            if (wav != null && VoiceManager.play(wav, 1f)) return@launch
            toast("فشل الصوت السحابي:\n${TtsCloud.lastError}\nجاري تجربة صوت الهاتف...")
            speakLocal(VoiceManager.SAMPLE)
        }
    }

    private fun diag() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val sb = StringBuilder()
        sb.append("صوت الوسائط: ${am.getStreamVolume(AudioManager.STREAM_MUSIC)} من ${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}\n")
        sb.append("الوضع الهادئ: ${if (Quiet.active()) "مفعّل (الصوت ${(Quiet.volume() * 100).toInt()}%)" else "غير مفعّل"}\n")
        val t = tts
        sb.append("محرك صوت الهاتف: ${t?.defaultEngine ?: "لا يوجد"}\n")
        sb.append("اللغة العربية في صوت الهاتف: ${if (ttsOk) "متوفرة ✓" else "غير مثبتة ✗ (اضغط «إعدادات صوت الهاتف»)"}\n")
        sb.append("مفتاح الصوت: ${if (Prefs.voiceKey().isBlank()) "غير موجود ✗" else "موجود ✓"}\n")
        sb.append("آخر خطأ للصوت السحابي: ${TtsCloud.lastError.ifBlank { "لا يوجد" }}\n")
        sb.append("المزود: ${Prefs.str("tts_provider", "groq")} | جوجل المجاني: ${if (Prefs.bool("tts_google", true)) "مفعّل" else "متوقف"}")
        AlertDialog.Builder(this).setTitle("تشخيص الصوت").setMessage(sb.toString()).setPositiveButton("حسناً", null).show()
    }

    private fun speakLocal(t: String) {
        if (ttsOk) tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "settings")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------- عناصر الواجهة ----------
    private fun text(t: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, px(6), 0, px(6)); box.addView(this)
    }
    private fun section(t: String) {
        text(t, 18f, bold = true).apply { setTextColor(0xFF86D7FF.toInt()); setPadding(0, px(26), 0, px(6)) }
    }
    private fun hint(t: String) { text(t, 13f).apply { alpha = .75f } }
    private fun label(t: String) { text(t, 15f) }

    private fun button(t: String, onClick: () -> Unit) {
        box.addView(Button(this).apply { text = t; setOnClickListener { onClick() } },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })
    }

    private fun field(l: String, key: String, def: String, secret: Boolean = false) {
        label(l)
        val e = EditText(this).apply {
            setText(Prefs.str(key, def)); setSingleLine(true); gravity = Gravity.START
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
            doAfterTextChanged { Prefs.putStr(key, it.toString()) }
        }
        box.addView(e, FULL)
    }

    /** حقل نموذج + قائمة منسدلة بالنماذج المتاحة (بعد فحص المفتاح) */
    private fun modelField(l: String, key: String, def: String, filter: (String) -> Boolean) {
        label(l)
        val e = EditText(this).apply {
            setText(Prefs.str(key, def)); setSingleLine(true); gravity = Gravity.START
            doAfterTextChanged { Prefs.putStr(key, it.toString().trim()) }
        }
        box.addView(e, FULL)
        val ids = Prefs.modelsCache().filter(filter)
        if (ids.isNotEmpty()) {
            val sp = Spinner(this)
            sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                listOf("▼ اختر من النماذج المتاحة (${ids.size})") + ids)
            sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { if (pos > 0) e.setText(ids[pos - 1]) }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            box.addView(sp, FULL)
        }
    }

    /** اسم الصوت + قائمة الأصوات + زر تجربة الصوت */
    private fun voiceField() {
        label("اسم الصوت (noura / lulwa / fahad / abdullah)")
        val e = EditText(this).apply {
            setText(Prefs.str("tts_voice", Defaults.TTS_VOICE)); setSingleLine(true); gravity = Gravity.START
            doAfterTextChanged { Prefs.putStr("tts_voice", it.toString().trim()) }
        }
        box.addView(e, FULL)
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            listOf("▼ اختر صوتاً") + VoiceManager.VOICES)
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { if (pos > 0) e.setText(VoiceManager.VOICES[pos - 1]) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        box.addView(sp, FULL)
        button("تجربة الصوت") { previewVoice(e.text.toString().trim()) }
    }

    private fun multiField(l: String, key: String, def: String) {
        label(l)
        val e = EditText(this).apply {
            setText(Prefs.str(key, def)); minLines = 6; maxLines = 14; gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            doAfterTextChanged { Prefs.putStr(key, it.toString()) }
        }
        box.addView(e, FULL)
    }

    private fun number(l: String, key: String, def: Int) {
        label(l)
        val e = EditText(this).apply {
            setText(Prefs.int(key, def).toString()); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(true)
            doAfterTextChanged { it.toString().toIntOrNull()?.let { v -> Prefs.putInt(key, v.coerceIn(0, 100)) } }
        }
        box.addView(e, FULL)
    }

    private fun switch(l: String, key: String, def: Boolean) {
        box.addView(SwitchCompat(this).apply {
            text = l; isChecked = Prefs.bool(key, def); setPadding(0, px(8), 0, px(8))
            setOnCheckedChangeListener { _, v -> Prefs.putBool(key, v) }
        }, FULL)
    }

    private fun choice(l: String, key: String, opts: List<Pair<String, String>>, def: String) {
        label(l)
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opts.map { it.second })
        sp.setSelection(opts.indexOfFirst { it.first == Prefs.str(key, def) }.coerceAtLeast(0))
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { Prefs.putStr(key, opts[pos].first) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        box.addView(sp, FULL)
    }

    private fun time(l: String, key: String, def: Int) {
        fun fmt(m: Int) = "%02d:%02d".format(m / 60, m % 60)
        val b = Button(this)
        b.text = "$l: ${fmt(Prefs.int(key, def))}"
        b.setOnClickListener {
            val cur = Prefs.int(key, def)
            TimePickerDialog(this, { _, h, m -> Prefs.putInt(key, h * 60 + m); b.text = "$l: ${fmt(h * 60 + m)}" },
                cur / 60, cur % 60, true).show()
        }
        box.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })
    }
}
