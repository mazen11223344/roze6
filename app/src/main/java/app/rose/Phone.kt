package app.rose

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Batt(val level: Int, val charging: Boolean, val plugged: Int)

object Phone {
    @Suppress("DEPRECATION")
    fun isOnline(c: Context): Boolean {
        val n = c.getSystemService(ConnectivityManager::class.java)?.activeNetworkInfo
        return n != null && n.isConnected
    }

    fun battery(c: Context): Batt {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val lv = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val sc = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val pl = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return Batt(if (lv < 0) 0 else lv * 100 / sc,
            st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL, pl)
    }

    fun torch(c: Context, on: Boolean): Boolean = try {
        val cm = c.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            val ch = cm.getCameraCharacteristics(it)
            ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
        if (id == null) false else { cm.setTorchMode(id, on); true }
    } catch (e: Exception) { false }

    fun alarm(c: Context, h: Int, m: Int): Boolean = try {
        c.startActivity(Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "روز").putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    fun timer(c: Context, sec: Int): Boolean = try {
        c.startActivity(Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, sec).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    /** أندرويد لا يسمح لتطبيق بتبديل وضع USB تلقائياً؛ نفتح أقرب شاشة إعدادات ويختار المستخدم. */
    fun openUsbSettings(c: Context): Boolean {
        val tries = listOf(
            Intent().setClassName("com.android.settings", "com.android.settings.deviceinfo.UsbModeChooserActivity"),
            Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in tries) {
            try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (e: Exception) { }
        }
        return false
    }

    fun timeText(): String = SimpleDateFormat("h:mm a", Locale("ar")).format(Date())
    fun dateText(): String = SimpleDateFormat("EEEE d MMMM yyyy", Locale("ar")).format(Date())

    fun listenerEnabled(c: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackageNames(c).contains(c.packageName)
}

/** مخزن الإشعارات المحلي (آخر 40 إشعاراً) ليبقى متاحاً بدون إنترنت. */
object NotifStore {
    data class N(val app: String, val title: String, val text: String, val time: Long, val read: Boolean, val pkg: String = "")

    private val messaging = setOf("com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.google.android.apps.messaging",
        "com.android.mms", "com.sonyericsson.conversations", "com.facebook.orca", "com.instagram.android", "org.thoughtcrime.securesms")

    private fun sp(c: Context) = c.getSharedPreferences("notifs", Context.MODE_PRIVATE)

    @Synchronized private fun load(c: Context): MutableList<N> {
        val out = mutableListOf<N>()
        try {
            val a = JSONArray(sp(c).getString("l", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out += N(o.getString("a"), o.getString("t"), o.getString("x"), o.getLong("m"), o.getBoolean("r"), o.optString("p"))
            }
        } catch (e: Exception) { }
        return out
    }

    @Synchronized private fun save(c: Context, l: List<N>) {
        val a = JSONArray()
        l.takeLast(40).forEach {
            a.put(JSONObject().put("a", it.app).put("t", it.title).put("x", it.text).put("m", it.time).put("r", it.read).put("p", it.pkg))
        }
        sp(c).edit().putString("l", a.toString()).apply()
    }

    @Synchronized fun add(c: Context, n: N) { val l = load(c); l += n; save(c, l) }
    @Synchronized fun unread(c: Context): List<N> = load(c).filter { !it.read }
    @Synchronized fun markAllRead(c: Context) { save(c, load(c).map { it.copy(read = true) }) }

    /** المرسلون (غير المقروء) من تطبيقات المراسلة مع عدد الرسائل */
    fun senders(c: Context): List<Pair<String, Int>> {
        val u = unread(c)
        val m = u.filter { it.pkg in messaging }.ifEmpty { u }
        return m.groupBy { it.title.ifBlank { it.app } }.map { it.key to it.value.size }
    }

    /** آخر رسائل مرسل معين (بحث بالاسم) */
    fun from(c: Context, name: String): List<N> {
        val q = Cmds.norm(name)
        return load(c).filter { Cmds.norm(it.title).contains(q) || q.contains(Cmds.norm(it.title)) && it.title.isNotBlank() }.takeLast(3)
    }
}

data class Clock(val h: Int, val m: Int, val amb: Boolean)

sealed class Cmd {
    object None : Cmd()
    object Look : Cmd()
    object Time : Cmd()
    object DateQ : Cmd()
    object Notifs : Cmd()
    object Stop : Cmd()
    object Usb : Cmd()
    object Battery : Cmd()
    object Brief : Cmd()
    object Senders : Cmd()
    object NotesRead : Cmd()
    object NotesClear : Cmd()
    object Reminders : Cmd()
    object HideOverlay : Cmd()
    object OpenChat : Cmd()
    object GoFace : Cmd()
    object CamOpen : Cmd()
    object CamClose : Cmd()
    object Explain : Cmd()
    object GoodNight : Cmd()
    object Dismiss : Cmd()
    object Thanks : Cmd()
    object AlarmList : Cmd()
    class Flash(val on: Boolean) : Cmd()
    class Button(val show: Boolean) : Cmd()
    class Search(val query: String) : Cmd()
    class ReadFrom(val name: String) : Cmd()
    class NoteAdd(val text: String) : Cmd()
    class Remind(val sec: Long?, val text: String) : Cmd()
    class OpenApp(val name: String, val strict: Boolean, val rest: String?) : Cmd()
    class CloseApp(val name: String) : Cmd()
    class CamSwitch(val front: Boolean, val look: Boolean) : Cmd()
    class Volume(val kind: Int) : Cmd()
    class Toggle(val wifi: Boolean, val on: Boolean) : Cmd()
    class Call(val target: String) : Cmd()
    class TimerCmd(val sec: Long) : Cmd()
    class AlarmSet(val clock: Clock) : Cmd()
    class AlarmAfter(val sec: Long) : Cmd()
    class AlarmEdit(val clock: Clock?, val sec: Long?) : Cmd()
    class AlarmCancel(val all: Boolean) : Cmd()
    class Ui(val kind: String, val arg: String) : Cmd()
}

/** فهم الأوامر محلياً: فوري ويعمل بدون إنترنت، وما لا يُفهم هنا يذهب للذكاء الاصطناعي. */
object Cmds {
    private const val AR_DIGITS = "٠١٢٣٤٥٦٧٨٩"

    fun norm(s: String): String = s.map { c -> val i = AR_DIGITS.indexOf(c); if (i >= 0) '0' + i else c }.joinToString("")
        .replace(Regex("[\u064B-\u0652\u0640]"), "")
        .replace(Regex("[أإآٱ]"), "ا")
        .replace('ى', 'ي').replace('ة', 'ه').lowercase().trim()

    private fun has(t: String, vararg k: String) = k.any { t.contains(it) }
    private val STOP = setOf("اسكتي", "اسكت", "اصمتي", "اصمت", "توقفي", "توقف", "كفايه", "بس", "خلاص")
    private val THANKS = setOf("شكرا", "شكرا لك", "شكرا الك", "شكرا يا روز", "يعطيك العافيه", "تسلمي", "مشكوره", "مشكور", "ممتاز شكرا", "تمام شكرا")
    private val OFF = arrayOf("اطف", "طفي", "اغلق", "اقفل", "سكر", "وقف", "ايقاف", "اوقف", "عطل")
    private val OPEN_VERBS = setOf("افتح", "افتحي", "شغل", "شغلي", "اطلق", "اطلقي")
    private val CLOSE_VERBS = setOf("اغلق", "اغلقي", "اقفل", "اقفلي", "سكر", "سكري", "انهي", "انهيي")
    private val FILL = setOf("تطبيق", "برنامج", "لي", "الى", "الي", "ل", "على", "هذا", "هذه", "التطبيق", "البرنامج", "الحالي", "الان")
    private val REM_STOP = setOf("ذكرني", "ذكريني", "ذكري", "بعد", "ان", "اني", "لي", "خلال", "في", "تذكير", "من", "فضلك", "ب", "انه")
    private val NOTE_STOP = setOf("دوني", "سجلي", "اكتبي", "احفظي", "دون", "سجل", "اكتب", "احفظ", "ملاحظه", "ملاحظتي", "هذي",
        "هذه", "لي", "عندي", "جديده", "ضيفي", "اضيفي", "ضيف", "اضف")
    private val CALL_STOP = setOf("اتصل", "اتصلي", "ب", "رقم", "لي", "على", "بالرقم", "الرقم", "كلمي")
    private val LOOK = arrayOf("ماذا تري", "شو تري", "ايش تري", "وش تري", "شنو تري", "ماذا امام", "شو قدام", "ايش قدام",
        "ما هذا", "ما هذه", "شو هذا", "شو هذه", "شو هاد", "ايش هذا", "ايش هذه", "وش هذا", "وش هذه",
        "شنو هذا", "شنو هذه", "انظري", "شوفي", "اقري", "اقرا")
    private val WORDS = mapOf("واحد" to 1, "اثنين" to 2, "ثلاثه" to 3, "ثلاث" to 3, "اربعه" to 4, "اربع" to 4, "خمسه" to 5, "خمس" to 5,
        "سته" to 6, "ست" to 6, "سبعه" to 7, "سبع" to 7, "ثمانيه" to 8, "ثمان" to 8, "تسعه" to 9, "تسع" to 9, "عشره" to 10, "عشر" to 10,
        "عشرين" to 20, "ثلاثين" to 30, "اربعين" to 40, "خمسين" to 50, "ستين" to 60)
    private val OPEN_SPLIT = Regex("^(?:افتح\\S*|شغل\\S*|اطلق\\S*)\\s+(.+?)\\s+(?:و|ثم|بعدين|وبعدين)\\s*((?:شغل|ابحث|اكتب|اضغط|ارسل|افتح|دور|سجل|صور|اختار|ادخل|حط|ضع)\\S*\\s*.*)$")

    private fun clean(s: String, stop: Set<String>) =
        s.split(Regex("\\s+")).filter { it.isNotBlank() && it !in stop }.joinToString(" ")

    /** يستخرج مدة (بالثواني) من نص مثل "بعد عشر دقائق" ويعيد النص المتبقي */
    fun parseDuration(s: String): Pair<Long, String>? {
        val specials = listOf("ربع ساعه" to 900L, "نصف ساعه" to 1800L, "نص ساعه" to 1800L, "ساعتين" to 7200L, "دقيقتين" to 120L)
        for ((k, v) in specials) if (s.contains(k)) return v to s.replace(k, "")
        val w = WORDS.keys.sortedByDescending { it.length }.joinToString("|")
        val m = Regex("(\\d+|$w)?\\s*(ثانيه|ثواني|دقيقه|دقايق|دقائق|ساعه|ساعات)").find(s) ?: return null
        // «الساعة 7» ليست مدة: نحتاج رقماً أو كلمة عدد قبل الوحدة، أو "بعد"
        if (m.groupValues[1].isEmpty() && !s.contains("بعد")) return null
        val g = m.groupValues[1]
        val n = if (g.isEmpty()) 1L else (g.toLongOrNull() ?: (WORDS[g] ?: 1).toLong())
        val mult = when (m.groupValues[2]) { "ثانيه", "ثواني" -> 1L; "دقيقه", "دقايق", "دقائق" -> 60L; else -> 3600L }
        return n * mult to s.removeRange(m.range)
    }

    /** يستخرج وقتاً (ساعة ودقائق) مثل "الساعة 7:30" أو "الساعة سبعة ونص" */
    fun parseClock(t: String): Clock? {
        var h: Int? = null; var mi = 0
        val dm = Regex("(\\d{1,2})(?:[:.](\\d{2}))?").find(t)
        if (dm != null && !Regex("${Regex.escape(dm.value)}\\s*(ثانيه|ثواني|دقيقه|دقايق|دقائق|ساعه|ساعات)").containsMatchIn(t)) {
            h = dm.groupValues[1].toInt(); mi = dm.groupValues[2].toIntOrNull() ?: 0
        } else {
            val w = Regex("الساعه\\s+(\\S+)").find(t)?.groupValues?.get(1)
            h = w?.let { WORDS[it] }
        }
        if (h == null) return null
        if (mi == 0) {
            if (has(t, "ونصف", "ونص")) mi = 30
            else if (has(t, "وربع")) mi = 15
            else if (has(t, "وثلث")) mi = 20
            else if (has(t, "الا ربع")) { mi = 45; h = if (h == 1) 12 else h - 1 }
        }
        val pm = has(t, "مساء", "عصر", "ليل", "بعد الظهر"); val am = has(t, "صباح", "فجر")
        val amb = !pm && !am && h in 1..12
        if (pm && h < 12) h += 12
        if (am && h == 12) h = 0
        return if (h in 0..23 && mi in 0..59) Clock(h, mi, amb) else null
    }

    fun parse(raw: String, name: String): Cmd {
        val n = norm(name)
        val rawN = norm(raw)
        val t = rawN.split(Regex("\\s+")).filter { it != n && it != "يا" }.joinToString(" ")
        val toks = t.split(" ")

        // محادثات اجتماعية: نوم / وداع / شكر
        if (has(rawN, "تصبحين على خير", "تصبحي على خير", "تصبح على خير", "وضع النوم", "روحي نامي", "نامي")) return Cmd.GoodNight
        if (has(rawN, "بندهلك", "بنادي", "بنادي", "بندهلي", "بنادلك", "ما بدي شي", "لما احتاجك", "اذا احتجتك", "انتهينا", "مع السلامه", "باي باي", "بدي ياكي"))
            return Cmd.Dismiss
        if (t in THANKS || (has(t, "شكرا") && toks.size <= 3)) return Cmd.Thanks
        if (t in STOP) return Cmd.Stop

        if (has(t, "الزر")) return Cmd.Button(!has(t, "اخف", "شيل", "ازل", "الغ", "اقفل", "اغلق"))
        if (has(t, "فلاش", "كشاف", "فانوس", "ضوء الجوال", "ضوء الهاتف")) return Cmd.Flash(!has(t, *OFF))
        if (has(t, "واي فاي", "وايفاي", "wifi", "wi-fi", "بلوتوث", "بلوتوس", "bluetooth") && has(t, *OFF, "شغل", "فعل", "افتح"))
            return Cmd.Toggle(!has(t, "بلوتوث", "بلوتوس", "bluetooth"), !has(t, *OFF))
        if (has(t, "الصوت")) {
            if (has(t, "اقصي", "كامل", "اعلي صوت")) return Cmd.Volume(2)
            if (has(t, "كتم", "اكتم", "صامت")) return Cmd.Volume(0)
            if (has(t, "ارفع", "زيد", "اعلي", "عالي")) return Cmd.Volume(1)
            if (has(t, "اخفض", "خفض", "نزل", "قلل", "خفف")) return Cmd.Volume(-1)
        }
        if (has(t, "النافذه", "الدايره", "الدائره", "الفقاعه") && has(t, "اخف", "اغلق", "اقفل", "سكر", "شيل")) return Cmd.HideOverlay

        // الكاميرا: تبديل / فتح دائم / إغلاق
        if (has(t, "كاميرا", "كاميره") && has(t, "اماميه", "امامي", "خلفيه", "خلفي", "سيلفي"))
            return Cmd.CamSwitch(has(t, "اماميه", "امامي", "سيلفي"), has(t, *LOOK))
        if (has(t, "كاميرا", "كاميره", "عينك") && has(t, "اغلق", "اقفل", "سكر", "طفي", "اطفي", "وقف")) return Cmd.CamClose
        if (has(t, "كاميرا", "كاميره", "عينك") && has(t, "افتح", "شغل") && !has(t, "تطبيق")) return Cmd.CamOpen

        // فتح واجهات روز نفسها
        if (has(rawN, "الشات", "الدردشه", "المحادثه", "تطبيق روز", "شات روز") && has(rawN, "افتح", "شغل", "روح", "ارجع", "وريني", "اظهر", "طلع"))
            return Cmd.OpenChat
        if (has(rawN, "الوجه", "واجهه روز") && has(rawN, "افتح", "شغل", "روح", "ارجع", "وريني", "اظهر")) return Cmd.GoFace

        if (has(t, "usb", "يو اس بي", "يو اس بى", "يوإس بي")) return Cmd.Usb

        if (has(t, "ماذا علي الشاشه", "اشرحي لي الشاشه", "اشرحي ما علي الشاشه", "شو علي الشاشه", "ماذا افعل هنا", "ساعديني هنا",
                "وين اضغط", "ما هذه الشاشه", "اشرحي لي هذه الشاشه", "اقري الشاشه", "اقري ما علي الشاشه", "ماذا يوجد علي الشاشه"))
            return Cmd.Explain

        // أوامر الشاشة (تحتاج خدمة الوصول)
        val f0 = toks.firstOrNull()
        if (f0 in setOf("اضغط", "اضغطي", "انقر", "انقري", "دوسي", "ادوس")) {
            val arg = toks.drop(1).filter { it != "علي" && it != "زر" }.joinToString(" ")
            if (arg.isNotBlank()) return Cmd.Ui("click", arg)
        }
        if ((f0 == "اكتب" || f0 == "اكتبي") && toks.getOrNull(1) == "في") return Cmd.Ui("type", toks.drop(2).joinToString(" "))
        if (has(t, "للخلف", "زر الرجوع", "ارجعي خطوه")) return Cmd.Ui("back", "")
        if (has(t, "الشاشه الرئيسيه", "الصفحه الرئيسيه", "روحي للرئيسيه", "اذهبي للرئيسيه")) return Cmd.Ui("home", "")
        if (has(t, "التطبيقات الاخيره", "اخر التطبيقات", "التطبيقات المفتوحه")) return Cmd.Ui("recents", "")
        if (has(t, "الاشعارات") && has(t, "افتح", "اسحب", "اظهر", "نزل") && !has(t, "هل", "عندي", "اقر")) return Cmd.Ui("shade", "")
        if (has(t, "مرري", "انزلي", "اسحبي", "scroll")) return Cmd.Ui(if (has(t, "لاعلي", "فوق", "للاعلي", "لفوق")) "up" else "down", "")
        if (has(t, "اقفلي الشاشه", "اطفي الشاشه", "اقفلي الهاتف", "قفل الشاشه")) return Cmd.Ui("lock", "")

        // اغلاق تطبيق
        if (f0 != null && f0 in CLOSE_VERBS) {
            val nm = toks.drop(1).filter { it !in FILL }.joinToString(" ")
            if (nm.isNotBlank()) return Cmd.CloseApp(nm)
            if (has(t, "تطبيق", "التطبيق", "الحالي", "هذا", "هذه")) return Cmd.CloseApp("")
        }

        // افتح / شغّل تطبيقاً بالاسم (مع مهمة إضافية: «افتحي يوتيوب وشغلي أغنية»)
        if (f0 != null && f0 in OPEN_VERBS) {
            val sp = OPEN_SPLIT.find(t)
            if (sp != null) {
                val nm = sp.groupValues[1].split(" ").filter { it !in FILL }.joinToString(" ")
                if (nm.isNotBlank()) return Cmd.OpenApp(nm, strict = true, rest = sp.groupValues[2])
            }
            val nm = toks.drop(1).filter { it !in FILL }.joinToString(" ")
            if (nm.isNotBlank()) return Cmd.OpenApp(nm, strict = f0.startsWith("افتح"), rest = null)
        }

        if (has(t, "تذكيراتي", "تذكيرات")) return Cmd.Reminders
        if (Regex("ذكر(ي)?ني|ذكري ").containsMatchIn(t)) {
            val d = parseDuration(t)
            return Cmd.Remind(d?.first, clean(d?.second ?: t, REM_STOP))
        }
        if (has(t, "ملاحظات")) return if (has(t, "امسح", "احذف", "نظف", "الغ")) Cmd.NotesClear else Cmd.NotesRead
        if (has(t, "ملاحظه") && has(t, "دون", "سجل", "اكتب", "احفظ", "ضيف", "اضف")) return Cmd.NoteAdd(clean(t, NOTE_STOP))
        if (has(t, "بطاريه", "نسبه الشحن", "كم الشحن", "مستوي الشحن")) return Cmd.Battery
        if (has(t, "ما الجديد", "شو الجديد", "وش الجديد", "ايش الجديد", "ماذا الجديد", "ملخص")) return Cmd.Brief
        if (has(t, "من ارسل", "مين ارسل", "من راسل", "مين راسل", "من كلمني", "مين كلمني", "من بعث", "مين بعث")) return Cmd.Senders
        if (has(t, "رساله") && has(t, "اقر", "اسمع", "سمع")) {
            val i = toks.indexOfFirst { it.contains("رساله") }
            val nm = toks.drop(i + 1).filter { it != "من" && it != "لي" && it != "ل" }.joinToString(" ")
            return if (nm.isBlank()) Cmd.Notifs else Cmd.ReadFrom(nm)
        }
        if (has(t, "رسايل", "رسائل", "اشعار", "واتس", "وصلني", "وصلتني")) return Cmd.Notifs

        // المنبهات: ضبط / تعديل / إلغاء / عرض
        if (has(t, "منبه", "منبهات", "نبهني", "ايقظني", "صحيني")) {
            val clock = parseClock(t); val dur = parseDuration(t)
            when {
                has(t, "الغ", "احذف", "امسح", "شيل", "ازل", "كنسل", "وقف", "اوقف", "ايقاف") -> return Cmd.AlarmCancel(has(t, "كل", "جميع", "منبهات"))
                has(t, "عدل", "غير", "بدل", "حول", "اجل", "قدم", "اخر") && (clock != null || dur != null) -> return Cmd.AlarmEdit(clock, dur?.first)
                clock == null && dur == null && has(t, "كم منبه", "اي منبه", "منبهاتي", "عندي منبه", "المنبهات", "متي المنبه", "لما المنبه") -> return Cmd.AlarmList
                dur != null -> return Cmd.AlarmAfter(dur.first)
                clock != null -> return Cmd.AlarmSet(clock)
            }
        }
        if (has(t, "مؤقت", "تايمر")) parseDuration(t)?.let { return Cmd.TimerCmd(it.first) }

        if (has(t, "اتصل", "كلمي ب")) {
            val target = toks.filter { it !in CALL_STOP }.joinToString(" ")
            if (target.isNotBlank()) return Cmd.Call(target)
        }
        if (has(t, "الساعه", "كم الوقت", "الوقت الان", "الوقت كم") && !has(t, "منبه", "مؤقت", "نبه", "ايقظ", "ذكر"))
            return Cmd.Time
        if (has(t, "تاريخ", "اي يوم", "ايش اليوم", "وش اليوم", "شو اليوم")) return Cmd.DateQ
        if (has(t, "ابحث", "بحث عن", "اخبار", "اخر اخبار", "ما اخر", "شو اخر", "وش اخر", "ايش اخر", "سعر", "اسعار", "طقس",
                "نتيجه مباراه", "ايش صار", "وش صار", "شو صار", "ماذا حدث")) return Cmd.Search(raw)
        if (has(t, *LOOK)) return Cmd.Look
        return Cmd.None
    }
}

/** تحليل رد النموذج: وسوم التعبير [happy] ووسوم التنفيذ [act:...] */
object Parser {
    private val tag = Regex("\\[(neutral|happy|sad|surprised|angry|thinking|laugh|love|sleepy|cry|act)(?::([^\\]]*))?\\]")
    class Out(val segs: List<Speaker.Seg>, val acts: List<List<String>>)

    fun parse(raw: String): Out {
        val s = raw.replace(Regex("[*_#`>]"), "")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("【[^】]*】"), "")
            .replace(Regex("\\[\\d+]"), "")
        val segs = mutableListOf<Speaker.Seg>()
        val acts = mutableListOf<List<String>>()
        var emo = Emotion.NEUTRAL
        var last = 0
        fun flush(end: Int) {
            val t = s.substring(last, end).trim()
            if (t.isNotEmpty()) segs += Speaker.Seg(emo, t)
        }
        for (m in tag.findAll(s)) {
            flush(m.range.first)
            last = m.range.last + 1
            val nm = m.groupValues[1]
            if (nm == "act") acts += m.groupValues[2].split(":") else emo = Emotion.valueOf(nm.uppercase())
        }
        flush(s.length)
        return Out(segs, acts)
    }
}
