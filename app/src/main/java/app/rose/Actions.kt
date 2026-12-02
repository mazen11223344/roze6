package app.rose

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** أوامر النظام المحلية: تنفَّذ فوراً على الجهاز دون أي اتصال بالإنترنت. */
object Actions {
    fun volume(c: Context, kind: Int) {
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val s = AudioManager.STREAM_MUSIC
        when (kind) {
            1 -> { am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, 0); am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI) }
            -1 -> { am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, 0); am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }
            0 -> am.setStreamVolume(s, 0, AudioManager.FLAG_SHOW_UI)
            else -> am.setStreamVolume(s, am.getStreamMaxVolume(s), AudioManager.FLAG_SHOW_UI)
        }
    }

    @Suppress("DEPRECATION")
    fun wifi(c: Context, on: Boolean): Boolean = try {
        (c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).setWifiEnabled(on)
    } catch (e: Exception) { false }

    @Suppress("DEPRECATION")
    fun bluetooth(on: Boolean): Boolean {
        return try {
            val a = BluetoothAdapter.getDefaultAdapter() ?: return false
            if (on) a.enable() else a.disable()
        } catch (e: Exception) { false }
    }

    private fun part(h24: Int) = when {
        h24 < 12 -> "صباحاً"; h24 < 15 -> "ظهراً"; h24 < 18 -> "عصراً"; h24 < 21 -> "مساءً"; else -> "ليلاً"
    }

    fun timeWords(h24: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY), m: Int = Calendar.getInstance().get(Calendar.MINUTE)): String {
        var h = h24 % 12; if (h == 0) h = 12
        return "الساعة الآن ${Ar.num(h)}" + (if (m == 0) " تماماً" else " و${Ar.num(m)} دقيقة") + " ${part(h24)}"
    }

    fun dateWords(): String {
        val d = Date(); val l = Locale("ar")
        val day = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
        return "اليوم ${SimpleDateFormat("EEEE", l).format(d)}، ${Ar.num(day)} ${SimpleDateFormat("MMMM", l).format(d)} ${SimpleDateFormat("yyyy", l).format(d)}"
    }

    // ------------------------------------------------------------------ التطبيقات
    private val alias = mapOf("يوتيوب" to "youtube", "واتساب" to "whatsapp", "واتس" to "whatsapp", "كروم" to "chrome",
        "جوجل" to "google", "قوقل" to "google", "خرائط" to "maps", "جيميل" to "gmail", "تيليجرام" to "telegram",
        "تلجرام" to "telegram", "انستقرام" to "instagram", "انستا" to "instagram", "فيسبوك" to "facebook", "فيس بوك" to "facebook",
        "فيس" to "facebook", "تويتر" to "twitter", "تيك توك" to "tiktok", "سناب" to "snapchat", "نتفليكس" to "netflix",
        "سبوتيفاي" to "spotify", "حاسبه" to "calculator", "ساعه" to "clock", "منبه" to "clock", "صور" to "photos",
        "معرض" to "gallery", "هاتف" to "phone", "جهات" to "contacts", "رسايل" to "messag", "رسائل" to "messag",
        "ملفات" to "files", "متجر" to "play store", "بلاي ستور" to "play store", "ماسنجر" to "messenger", "تقويم" to "calendar")

    private fun launcherList(ctx: Context): List<ResolveInfo> =
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)

    fun findApp(ctx: Context, name: String): ResolveInfo? {
        val q = Cmds.norm(name).removePrefix("ال").trim()
        if (q.isBlank()) return null
        val pm = ctx.packageManager
        val a = alias.entries.firstOrNull { q.contains(it.key) }?.value
        var best: ResolveInfo? = null; var bs = 0
        for (r in launcherList(ctx)) {
            val pkg = r.activityInfo.packageName
            if (pkg == ctx.packageName) continue
            val label = Cmds.norm(r.loadLabel(pm).toString())
            var s = 0
            for (k in listOfNotNull(q, a)) {
                s = maxOf(s, when {
                    label == k -> 4
                    label.startsWith(k) -> 3
                    label.contains(k) -> 2
                    pkg.lowercase().contains(k) -> 1
                    else -> 0
                })
            }
            if (s > bs) { bs = s; best = r }
        }
        return best
    }

    private fun special(ctx: Context, q: String): Pair<String, Intent>? = when {
        q == "روز" || q == "شات" || q == "محادثه" || q == "الشات" -> "شات روز" to Intent(ctx, ChatActivity::class.java)
        q == "وجه" || q == "الوجه" -> "وجه روز" to Intent(ctx, MainActivity::class.java)
        q == "كاميره" || q == "كاميرا" -> "الكاميرا" to Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        q == "اعدادات" || q == "الاعدادات" -> "الإعدادات" to Intent(Settings.ACTION_SETTINGS)
        q.contains("واي فاي") || q.contains("وايفاي") -> "إعدادات الواي فاي" to Intent(Settings.ACTION_WIFI_SETTINGS)
        q.contains("بلوتوث") -> "إعدادات البلوتوث" to Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        else -> null
    }

    fun openApp(ctx: Context, name: String): String? {
        val q = Cmds.norm(name).removePrefix("ال").trim()
        if (q.isBlank()) return null
        special(ctx, q)?.let { (label, i) ->
            return try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); label } catch (e: Exception) { null }
        }
        val r = findApp(ctx, name) ?: return null
        return try {
            ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(r.activityInfo.packageName, r.activityInfo.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            r.loadLabel(ctx.packageManager).toString()
        } catch (e: Exception) { null }
    }

    private fun goHome(ctx: Context) {
        val a = RoseAccess.inst
        if (a != null) a.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        else ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** يغلق تطبيقاً: يرجع للشاشة الرئيسية ثم ينهي عملياته. name فارغ = التطبيق الحالي، «كل» = كل التطبيقات. */
    suspend fun closeApp(ctx: Context, name: String): String? {
        val pm = ctx.packageManager
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (name == "كل" || name == "كلها" || name == "الكل" || name.startsWith("كل ")) {
            goHome(ctx); delay(600)
            for (r in launcherList(ctx)) if (r.activityInfo.packageName != ctx.packageName) am.killBackgroundProcesses(r.activityInfo.packageName)
            return "كل التطبيقات"
        }
        val pkg: String; val label: String
        if (name.isBlank()) {
            pkg = RoseAccess.lastApp
            if (pkg.isBlank()) return null
            label = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }
        } else {
            val r = findApp(ctx, name) ?: return null
            pkg = r.activityInfo.packageName; label = r.loadLabel(pm).toString()
        }
        goHome(ctx); delay(700)
        am.killBackgroundProcesses(pkg)
        return label
    }

    // ------------------------------------------------------------------ الاتصال (مطابقة ذكية للأسماء)
    const val NO_PERM = "__NOPERM"

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val t = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = t
            }
        }
        return d[b.length]
    }

    private fun toks(s: String) = Cmds.norm(s).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.map { it.removePrefix("ال") }

    private fun score(query: List<String>, name: String): Int {
        val nt = toks(name)
        if (nt.isEmpty()) return 0
        if (nt == query) return 100
        var s = 0
        for (q in query) {
            val best = nt.minOfOrNull { n ->
                when {
                    n == q -> 0
                    n.startsWith(q) || q.startsWith(n) && n.length >= 3 -> 1
                    else -> lev(n, q) + 1
                }
            } ?: 99
            val tol = if (q.length >= 6) 3 else if (q.length >= 4) 2 else 1
            if (best <= tol) s += 40 - best * 8
        }
        return s
    }

    /** يتصل برقم أو باسم من جهات الاتصال. يعيد الاسم، أو NO_PERM، أو null إن لم يوجد */
    fun call(ctx: Context, target: String): String? {
        val digits = target.filter { it.isDigit() || it == '+' }
        var number = digits; var label = digits
        if (digits.length < 5) {
            if (ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return NO_PERM
            val q = toks(target).filter { it !in setOf("ب", "رقم", "لي") }
            if (q.isEmpty()) return null
            val P = ContactsContract.CommonDataKinds.Phone
            var bestScore = 0
            ctx.contentResolver.query(P.CONTENT_URI, arrayOf(P.DISPLAY_NAME, P.NUMBER), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val n = c.getString(0) ?: continue
                    val sc = score(q, n)
                    if (sc > bestScore) { bestScore = sc; label = n; number = c.getString(1) ?: "" }
                }
            }
            if (bestScore < 30 || number.isBlank()) return null
        }
        val canCall = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        ctx.startActivity(Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return label
    }
}
