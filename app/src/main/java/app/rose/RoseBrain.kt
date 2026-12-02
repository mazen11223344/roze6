package app.rose

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * عقل روز: يعمل في شاشة الوجه، وفي نافذة الدائرة العائمة (من الخدمة)، وفي الشات (بدون حلقة استماع).
 * أوضاع الاستماع (Prefs.listenMode): ptt = اضغط وتحدث | wake = كلمة التنبيه | auto = مستمر بدون كلمة.
 */
class RoseBrain(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val face: FaceView,
    private val eye: CameraEye
) {
    private val ears = Ears(ctx, face)
    private val speaker = Speaker(ctx, face)
    private val history = ArrayList<Pair<String, String>>()
    private val ptt = Channel<Unit>(Channel.CONFLATED)
    private val lock = Mutex()
    private var loop: Job? = null
    private var speakJob: Job? = null
    private var listenJob: Job? = null
    private var announce: String? = null
    private var lastOnline = true
    private var lastFail = 0L
    private var warnedKey = false
    @Volatile private var held = false
    @Volatile private var offlineUntil = 0L
    @Volatile private var bypassUntil = 0L

    val pushToTalk: Boolean get() = Prefs.listenMode() == "ptt"
    var speakEnabled = true                      // الشات: لا نطق للرسائل المكتوبة إلا إذا فُعّل
    var onMode: ((Boolean) -> Unit)? = null      // true = أظهر زر الميكروفون
    var onStatus: ((String) -> Unit)? = null     // حالة الميكروفون على الشاشة
    var onReply: ((String) -> Unit)? = null      // نص رد روز (للشات)
    var onUser: ((String) -> Unit)? = null       // ما فهمته من صوتك (للشات)
    var onActive: (() -> Unit)? = null           // سمعت النداء/بدأ تفاعل (لإظهار النافذة العائمة)

    private fun status(s: String) { onStatus?.invoke(s) }
    private fun wakeLabel() = Prefs.str("wake_name", "روز").ifBlank { "روز" }
    private fun idleStatus() = when (Prefs.listenMode()) {
        "ptt" -> "اضغط مع الاستمرار على الزر وتحدث"
        "wake" -> "قل «${wakeLabel()}» لتبدأ الحديث"
        else -> "جاري الاستماع..."
    }

    fun setHistory(h: List<Pair<String, String>>) { history.clear(); history.addAll(h.takeLast(12)) }
    fun reloadSettings() { onMode?.invoke(pushToTalk); status(idleStatus()) }
    fun start() { if (loop?.isActive != true) loop = scope.launch { run() } }

    fun stop() {
        loop?.cancel(); speakJob?.cancel(); listenJob?.cancel(); held = false
        face.setMode(Mode.IDLE); face.setEmotion(Emotion.NEUTRAL)
    }

    fun interrupt() { speakJob?.cancel() }
    /** لمسة على الوجه: إسكات + الاستماع 20 ثانية دون الحاجة لكلمة التنبيه */
    fun touch() { speakJob?.cancel(); bypassUntil = System.currentTimeMillis() + 20_000 }
    /** زر الميكروفون / زر الكاميرا الجانبي: ضغط = ابدأ التسجيل، رفع = أرسل */
    fun holdDown() { touch(); onActive?.invoke(); held = true; ptt.trySend(Unit) }
    fun holdUp() { held = false }

    fun setPushToTalk(v: Boolean, restart: Boolean) {
        if (v) Prefs.putStr("listen_mode", "ptt") else if (Prefs.listenMode() == "ptt") Prefs.putStr("listen_mode", "wake")
        onMode?.invoke(pushToTalk)
        announce = if (pushToTalk) "[happy] تمام، اضغط مع الاستمرار على الزر وتحدث."
                   else "[happy] تمام، قولي «${wakeLabel()}» وأنا أسمعك."
        status(idleStatus())
        if (restart) { loop?.cancel(); speakJob?.cancel(); loop = scope.launch { run() } }
    }

    // ------------------------------------------------------------------ واجهة الشات
    /** رسالة مكتوبة */
    fun submit(text: String, speak: Boolean) {
        scope.launch { speakEnabled = speak; handleLocked(text) }
    }

    /** رسالة مع صورة مرفقة (من معرض الصور) */
    fun submitImage(text: String, b64: String, speak: Boolean) {
        scope.launch { speakEnabled = speak; lock.withLock { chat(text.ifBlank { "ماذا ترى في هذه الصورة؟ اشرحيها لي." }, image = b64) } }
    }

    /** ميكروفون الشات: يستمع لجملة واحدة، ثم يعرضها كرسالة ويرد (بالصوت أيضاً) */
    fun listenOnce() {
        if (listenJob?.isActive == true) return
        listenJob = scope.launch {
            face.setMode(Mode.LISTENING); status("جاري الاستماع...")
            val online = isOnline()
            val t = if (online && Prefs.str("stt_engine", "groq") == "groq") {
                val p = ears.record(8000L); if (p == null) null else transcribe(p)
            } else ears.offline(preferOffline = !online)
            face.setMode(Mode.IDLE)
            if (t.isNullOrBlank()) { status(""); return@launch }
            onUser?.invoke(t)
            speakEnabled = true
            handleLocked(t)
        }
    }

    fun stopListening() { listenJob?.cancel(); face.setMode(Mode.IDLE); status("") }

    private fun isOnline() = Phone.isOnline(ctx) && Prefs.chatKey().isNotBlank() &&
        System.currentTimeMillis() > offlineUntil

    // ------------------------------------------------------------------ الحلقة الرئيسية
    private val HOLD = "\u0000HOLD"

    private suspend fun run() {
        face.setMode(Mode.IDLE); status(idleStatus())
        while (currentCoroutineContext().isActive) {
            if (Prefs.chatKey().isBlank()) {
                lastOnline = false
                if (!warnedKey) {
                    warnedKey = true
                    Toast.makeText(ctx, "لم يتم إدخال مفتاح Groq. افتح إعدادات روز من قائمة التطبيقات.", Toast.LENGTH_LONG).show()
                    say("[sad] ما عندي مفتاح Groq. افتح إعدادات روز من قائمة التطبيقات وأدخل المفتاح.", local = true)
                }
            }
            val online = isOnline()
            if (online != lastOnline) {
                lastOnline = online
                say(if (online) "[happy] رجع الإنترنت."
                    else "[sad] الإنترنت مقطوع. بشتغل بالوضع المحلي: الوقت والبطارية والإشعارات والملاحظات والفلاش وفتح التطبيقات.")
            }
            announce?.let { announce = null; say(it) }

            val pending = Events.ch.tryReceive().getOrNull()
            if (pending != null) { speakEvent(pending); continue }

            if (pushToTalk) {
                face.setMode(Mode.IDLE); status(idleStatus())
                val ev = select<Ev?> { ptt.onReceive { null }; Events.ch.onReceive { it } }
                if (ev != null) { speakEvent(ev); continue }
            }

            var (text, ev2) = coroutineScope {
                val h = async { hear(isOnline()) }
                val r = select<Pair<String?, Ev?>> {
                    h.onAwait { Pair(it, null) }
                    Events.ch.onReceive { Pair(null, it) }
                    if (!pushToTalk) ptt.onReceive { Pair(HOLD, null) }
                }
                h.cancel()
                r
            }
            if (text == HOLD) text = holdCycle(isOnline())      // زر جانبي/زر الشاشة أثناء الاستماع المستمر
            face.setMode(Mode.IDLE); status(idleStatus())
            if (ev2 != null) { speakEvent(ev2); continue }
            if (text.isNullOrBlank()) { delay(250); continue }
            handleLocked(text)
        }
    }

    private suspend fun speakEvent(ev: Ev) {
        if (System.currentTimeMillis() - ev.time > ev.ttl) return
        say(ev.text)
    }

    // ------------------------------------------------------------------ الاستماع وكلمة التنبيه
    private val noise = listOf("اشترك في القناة", "ترجمة نانسي", "شكرا على المشاهدة", "شكراً على المشاهدة")

    private fun wakeWords(): Set<String> {
        val n = Cmds.norm(wakeLabel())
        return if (n == "روز") setOf("روز", "رز", "روس", "rose", "ruz") else setOf(n)
    }

    private fun needWake(mode: String) =
        (mode == "wake" || (mode == "auto" && Quiet.active())) && System.currentTimeMillis() > bypassUntil

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, (70 * Quiet.volume()).toInt().coerceAtLeast(10))
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 180)
            Handler(Looper.getMainLooper()).postDelayed({ tg.release() }, 500)
        } catch (e: Exception) { }
    }

    private fun deviceStt() = Prefs.str("stt_engine", "groq") == "device"

    /** اضغط وتحدث: سجّل طالما الزر مضغوط */
    private suspend fun holdCycle(online: Boolean): String? {
        face.setMode(Mode.LISTENING); status("جاري الاستماع...")
        if (!online || deviceStt()) return ears.offline(preferOffline = !online)
        val pcm = ears.recordHold { held } ?: return null
        return transcribe(pcm)
    }

    private suspend fun hear(online: Boolean): String? {
        val mode = Prefs.listenMode()
        if (mode == "ptt") return holdCycle(online)
        face.setMode(if (mode == "wake") Mode.IDLE else Mode.LISTENING)
        status(idleStatus())
        if (!online || deviceStt()) {
            face.setMode(Mode.LISTENING)
            val t = ears.offline(preferOffline = !online) ?: return null
            return afterWake(t, mode, false)
        }
        val pcm = ears.record(null) ?: return null
        val t = transcribe(pcm) ?: return null
        return afterWake(t, mode, true)
    }

    private suspend fun afterWake(t: String, mode: String, online: Boolean): String? {
        if (!needWake(mode)) return t
        val ww = wakeWords()
        val toks = Cmds.norm(t).split(Regex("[\\s,.،؟?!]+")).filter { it.isNotBlank() }
        if (toks.none { it in ww }) return null                       // لم تُذكر كلمة التنبيه: تجاهل
        onActive?.invoke()
        val rest = toks.filter { it !in ww && it != "يا" }.joinToString(" ")
        if (rest.length >= 3) return t                                // "روز كم الساعة" في جملة واحدة
        beep(); face.setEmotion(Emotion.SURPRISED); face.setMode(Mode.LISTENING)
        status("سمعتك، تفضل...")
        return try {
            if (online) { val p = ears.record(7000L) ?: return null; transcribe(p) } else ears.offline()
        } finally { face.setEmotion(Emotion.NEUTRAL) }
    }

    private suspend fun transcribe(pcm: ByteArray): String? {
        face.setMode(Mode.THINKING); status("جاري التفكير...")
        return try {
            val t = withContext(Dispatchers.IO) { GroqClient.transcribe(Wav.encode(Wav.normalize(pcm))) }.trim()
            if (t.length < 2 || noise.any { t.contains(it) }) null else t
        } catch (e: IOException) { fail(e); null }
    }

    /** أي فشل في الاتصال أو المفتاح: رسالة Toast + نطق محلي، ولا يصمت التطبيق */
    private suspend fun fail(e: IOException) {
        val detail = when {
            e !is GroqClient.HttpError -> "تعذر الاتصال: ${e.message ?: "لا يوجد إنترنت"}"
            e.code == -1 -> e.message ?: "رد فارغ"
            else -> "Groq (${e.code}): ${e.message}"
        }
        if (e !is GroqClient.HttpError) { offlineUntil = System.currentTimeMillis() + 30_000; lastOnline = false }
        Toast.makeText(ctx, detail, Toast.LENGTH_LONG).show()
        onReply?.invoke("⚠ $detail")
        val now = System.currentTimeMillis()
        if (now - lastFail > 15_000) {
            lastFail = now
            say("[sad] تعذر الاتصال بـ Groq، يرجى التحقق من مفتاح API والإنترنت.", local = true, show = false)
        }
    }

    // ------------------------------------------------------------------ الأوامر
    private suspend fun handleLocked(text: String) = lock.withLock { handle(text) }

    private suspend fun handle(text: String) {
        onActive?.invoke()
        val name = wakeLabel()
        face.setMode(Mode.THINKING); status("جاري التفكير...")
        val online = isOnline()
        when (val c = Cmds.parse(text, name)) {
            is Cmd.Flash -> {
                val ok = Phone.torch(ctx, c.on)
                say(if (!ok) "[sad] ما قدرت أتحكم بالفلاش." else if (c.on) "[happy] تمام، شغلت الفلاش." else "[neutral] طفيته.")
            }
            Cmd.Look -> look(text, online)
            Cmd.Time -> say("[neutral] ${Actions.timeWords()}.")
            Cmd.DateQ -> say("[neutral] ${Actions.dateWords()}.")
            Cmd.Notifs -> notifs(text, online)
            Cmd.Stop -> RoseAlarms.stopRing()
            Cmd.Thanks -> say("[happy] العفو، أي وقت.")
            Cmd.GoodNight -> { say("[sleepy] تصبح على خير، أحلام سعيدة."); Sleep.enter(ctx) }
            Cmd.Dismiss -> {
                say("[happy] تمام، أنا هنا إذا احتجتني.")
                if (RoseApp.fg > 0) Sleep.enter(ctx) else RoseService.instance?.hideOverlay()
            }
            is Cmd.Button -> setPushToTalk(c.show, restart = false)
            Cmd.Usb -> say(if (Phone.openUsbSettings(ctx)) "[neutral] فتحت لك الإعدادات، اختر وضع USB اللي تبيه."
                           else "[sad] ما قدرت أفتح إعدادات USB.")
            Cmd.Battery -> say("[neutral] ${batteryLine()}.")
            Cmd.Brief -> brief(text, online)
            is Cmd.Search -> if (online) webSearch(c.query) else say("[sad] البحث في الإنترنت يحتاج اتصال، وما في إنترنت الحين.")
            Cmd.Senders -> senders(text, online)
            is Cmd.ReadFrom -> readFrom(c.name)
            is Cmd.NoteAdd ->
                if (c.text.isBlank()) say("[thinking] شو تبيني أكتب في الملاحظة؟")
                else { Notes.addNote(c.text); say("[happy] تمام، دونتها لك.") }
            Cmd.NotesRead -> {
                val l = Notes.notes()
                say(if (l.isEmpty()) "[neutral] ما عندك ملاحظات محفوظة."
                    else "[neutral] عندك ${Ar.num(l.size)} ملاحظات. " + l.takeLast(5).joinToString(". "))
            }
            Cmd.NotesClear -> { Notes.clearNotes(); say("[neutral] مسحت كل الملاحظات.") }
            is Cmd.Remind -> {
                val sec = c.sec
                if (sec == null) say("[thinking] متى تبيني أذكرك؟ قل لي مثلاً: ذكريني بعد عشر دقائق.")
                else { Notes.addReminder(ctx, sec, c.text.ifBlank { "تذكير" }); say("[happy] تمام، بذكرك ${Ar.duration(sec)}.") }
            }
            Cmd.Reminders -> {
                val l = Notes.reminders()
                say(if (l.isEmpty()) "[neutral] ما عندك تذكيرات قادمة."
                    else "[neutral] عندك ${Ar.num(l.size)} تذكيرات قادمة: " + l.take(4).joinToString("، ") { it.text })
            }
            is Cmd.OpenApp -> {
                val label = Actions.openApp(ctx, c.name)
                when {
                    label != null -> {
                        if (c.rest != null) { say("[happy] فتحت $label، وبكمل الباقي."); runAgent(c.rest) }
                        else say("[happy] فتحت $label.")
                    }
                    c.strict -> say("[sad] ما لقيت تطبيق اسمه ${c.name}.")
                    online -> chat(text)
                    else -> say("[sad] ما لقيت تطبيق بهذا الاسم.")
                }
            }
            is Cmd.CloseApp -> {
                val r = Actions.closeApp(ctx, c.name)
                say(when {
                    r != null -> "[happy] أغلقت $r."
                    c.name.isBlank() -> "[sad] ما أعرف أي تطبيق مفتوح. فعّل خدمة الوصول من إعدادات روز أو قل لي اسم التطبيق."
                    else -> "[sad] ما لقيت تطبيق اسمه ${c.name}."
                })
            }
            Cmd.OpenChat -> { ctx.startActivity(android.content.Intent(ctx, ChatActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); say("[happy] تفضل، هذه شاشة المحادثة.") }
            Cmd.GoFace -> { Events.showFace(ctx); say("[happy] هذا وجهي.") }
            is Cmd.CamSwitch -> {
                Prefs.putBool("cam_front", c.front)
                say("[happy] تمام، حولت للكاميرا ${if (c.front) "الأمامية" else "الخلفية"}.")
                if (c.look) look(text, online) else if (hasCamPerm()) eye.open()
            }
            Cmd.CamOpen -> {
                if (!hasCamPerm()) say("[sad] ما عندي إذن الكاميرا.")
                else if (eye.open()) say("[happy] فتحت الكاميرا وبتبقى مفتوحة. قل لي: ماذا ترين؟ كل ما تبي.")
                else say("[sad] ما قدرت أفتح الكاميرا.")
            }
            Cmd.CamClose -> { eye.close(); say("[neutral] أغلقت الكاميرا.") }
            Cmd.Explain -> explain(text, online)
            is Cmd.Volume -> { Actions.volume(ctx, c.kind); say("[neutral] تمام.") }
            is Cmd.Toggle -> {
                val ok = if (c.wifi) Actions.wifi(ctx, c.on) else Actions.bluetooth(c.on)
                val what = if (c.wifi) "الواي فاي" else "البلوتوث"
                say(if (ok) "[happy] تمام، ${if (c.on) "شغلت" else "طفيت"} $what." else "[sad] ما قدرت أغير حالة $what.")
            }
            is Cmd.Call -> {
                when (val r = try { Actions.call(ctx, c.target) } catch (e: Exception) { null }) {
                    null -> say("[sad] ما لقيت ${c.target} في جهات الاتصال.")
                    Actions.NO_PERM -> say("[sad] ما عندي إذن جهات الاتصال. افتح شات روز وأعطني الإذن.")
                    else -> say("[happy] أتصل بـ $r.")
                }
            }
            is Cmd.TimerCmd -> { RoseAlarms.add(ctx, System.currentTimeMillis() + c.sec * 1000, "المؤقت"); say("[happy] تمام، بنبهك ${Ar.duration(c.sec)}.") }
            is Cmd.AlarmAfter -> { RoseAlarms.add(ctx, System.currentTimeMillis() + c.sec * 1000, "المنبه"); say("[happy] تمام، ضبطت المنبه ${Ar.duration(c.sec)}.") }
            is Cmd.AlarmSet -> {
                val a = RoseAlarms.add(ctx, RoseAlarms.nextTime(c.clock.h, c.clock.m, c.clock.amb), "المنبه")
                say("[happy] تمام، ضبطت المنبه على ${RoseAlarms.words(a)}.")
            }
            is Cmd.AlarmEdit -> {
                val at = c.clock?.let { RoseAlarms.nextTime(it.h, it.m, it.amb) } ?: (System.currentTimeMillis() + (c.sec ?: 0) * 1000)
                val cur = RoseAlarms.list().firstOrNull()
                val a = if (cur == null) RoseAlarms.add(ctx, at, "المنبه") else RoseAlarms.edit(ctx, cur, at)
                say("[happy] تمام، ${if (cur == null) "ما كان في منبه فضبطت واحد جديد" else "عدلت المنبه"} على ${RoseAlarms.words(a)}.")
            }
            is Cmd.AlarmCancel -> {
                val l = RoseAlarms.list()
                when {
                    RoseAlarms.isRinging() -> { RoseAlarms.stopRing(); say("[neutral] أسكتّ المنبه.") }
                    l.isEmpty() -> say("[neutral] ما عندك أي منبه.")
                    c.all -> { RoseAlarms.cancelAll(ctx); say("[happy] ألغيت كل المنبهات.") }
                    else -> { RoseAlarms.cancel(ctx, l.first()); say("[happy] ألغيت منبه ${RoseAlarms.words(l.first())}.") }
                }
            }
            Cmd.AlarmList -> {
                val l = RoseAlarms.list()
                say(if (l.isEmpty()) "[neutral] ما عندك أي منبه."
                    else "[neutral] عندك ${Ar.num(l.size)} منبهات: " + l.take(4).joinToString("، ") { RoseAlarms.words(it) })
            }
            Cmd.HideOverlay -> { RoseService.instance?.hideOverlay(); say("[neutral] تمام، أخفيت النافذة.") }
            is Cmd.Ui -> ui(c)
            Cmd.None -> if (online) chat(text)
                else say("[sad] ما أقدر أجاوب على هذا بدون إنترنت. بس أقدر أقول لك الوقت والبطارية، وأقرأ الإشعارات والملاحظات، وأشغل الفلاش وأفتح التطبيقات وأتصل.")
        }
        face.setMode(Mode.IDLE)
    }

    private suspend fun ui(c: Cmd.Ui) {
        val acc = RoseAccess.inst
        if (acc == null) { say("[sad] فعّل خدمة الوصول من إعدادات روز حتى أقدر أتحكم بالشاشة."); return }
        val ok = when (c.kind) {
            "click" -> acc.clickText(c.arg)
            "type" -> acc.typeText(c.arg)
            "back" -> acc.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> acc.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> acc.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
            "shade" -> acc.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "up" -> acc.scroll(false)
            "down" -> acc.scroll(true)
            "lock" -> Power.lockNow(ctx)
            else -> false
        }
        say(if (ok) "[happy] تمام." else if (c.kind == "lock") "[sad] لإطفاء الشاشة فعّل «مدير الجهاز» من إعدادات روز." else "[sad] ما قدرت أنفذ هذا.")
    }

    private suspend fun runAgent(goal: String) {
        if (!isOnline()) { say("[sad] تنفيذ المهام داخل التطبيقات يحتاج إنترنت."); return }
        if (RoseAccess.inst == null) { say("[sad] لتنفيذ المهام داخل التطبيقات فعّل خدمة الوصول من إعدادات روز."); return }
        face.setMode(Mode.THINKING)
        val r = try { Agent.run(goal) { status(it) } } catch (e: IOException) { fail(e); return }
        say("[happy] $r")
    }

    private suspend fun explain(text: String, online: Boolean) {
        val acc = RoseAccess.inst
        if (acc == null) { say("[sad] لأشوف شاشتك فعّل خدمة الوصول من إعدادات روز."); return }
        val screen = acc.readScreen(2500)
        if (screen.isBlank()) { say("[sad] ما قدرت أقرأ شي من الشاشة الحالية."); return }
        if (!online) { say("[sad] شرح الشاشة يحتاج إنترنت."); return }
        chat(text, extra = "محتوى الشاشة الحالية في تطبيق ${RoseAccess.lastApp} (النصوص الظاهرة، و[زر] = قابل للضغط):\n$screen\nاشرحي له ما على الشاشة وساعديه فيما يسأل بإيجاز وخطوات بسيطة")
    }

    private fun hasCamPerm() =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun batteryLine(): String {
        val b = Phone.battery(ctx)
        return "البطارية عند ${Ar.num(b.level)} بالمئة" + if (b.charging) " وتُشحن الآن" else ""
    }

    private suspend fun look(text: String, online: Boolean) {
        if (!online) { say("[sad] ما أقدر أشوف بدون إنترنت."); return }
        if (!hasCamPerm()) { say("[sad] ما عندي إذن الكاميرا. افتح إعدادات روز من قائمة التطبيقات وأعطني الإذن."); return }
        face.setMode(Mode.THINKING); status("جاري التقاط الصورة...")
        val img = eye.capture()
        if (img == null) { say("[sad] ما قدرت أفتح الكاميرا."); return }
        chat(text, image = img)
    }

    private suspend fun notifs(text: String, online: Boolean) {
        if (!Phone.listenerEnabled(ctx)) { say("[sad] ما عندي صلاحية قراءة الإشعارات. فعّلها لي من إعدادات روز."); return }
        val list = NotifStore.unread(ctx)
        if (list.isEmpty()) { say("[happy] ما عندك إشعارات جديدة."); return }
        NotifStore.markAllRead(ctx)
        if (online) {
            val digest = list.takeLast(8).joinToString("\n") { "- ${it.app}: ${it.title} — ${it.text}" }
            chat(text, extra = "الإشعارات الجديدة غير المقروءة:\n$digest\nأخبريه بها بإيجاز وبشكل طبيعي")
        } else {
            say("[neutral] عندك ${Ar.num(list.size)} إشعارات. " +
                list.takeLast(5).joinToString(". ") { "${it.app}، ${it.title}، ${it.text}" })
        }
    }

    private suspend fun senders(text: String, online: Boolean) {
        if (!Phone.listenerEnabled(ctx)) { say("[sad] ما عندي صلاحية قراءة الإشعارات. فعّلها لي من إعدادات روز."); return }
        val s = NotifStore.senders(ctx)
        if (s.isEmpty()) { say("[happy] ما وصلتك رسائل جديدة."); return }
        if (online) chat(text, extra = "المرسلون وعدد رسائلهم غير المقروءة: " + s.joinToString("، ") { "${it.first} (${it.second})" } +
            "\nأخبريه من أرسل له بإيجاز وبشكل طبيعي، واسأليه إن كان يريدك أن تقرأي رسالة أحدهم")
        else say("[neutral] وصلتك رسائل من: " + s.joinToString("، ") { it.first } + ".")
    }

    private suspend fun readFrom(name: String) {
        val l = NotifStore.from(ctx, name)
        if (l.isEmpty()) { say("[sad] ما لقيت رسالة من $name."); return }
        say("[neutral] " + l.joinToString(". ") { "رسالة من ${it.title}: ${it.text}" })
    }

    private suspend fun brief(text: String, online: Boolean) {
        val unread = if (Phone.listenerEnabled(ctx)) NotifStore.unread(ctx) else emptyList()
        val rems = Notes.reminders()
        val senders = NotifStore.senders(ctx).take(3).joinToString("، ") { it.first }
        if (online) {
            chat(text, extra = "ملخص الحالة: ${Actions.timeWords()}، ${batteryLine()}، " +
                "إشعارات غير مقروءة: ${unread.size}" + (if (senders.isNotEmpty()) " (أهمها من $senders)" else "") +
                "، تذكيرات قادمة: ${rems.size}" + (rems.firstOrNull()?.let { " (أقربها: ${it.text})" } ?: "") +
                "\nلخصي له الوضع كصديقة بجملتين أو ثلاث")
        } else {
            say("[happy] ${Actions.timeWords()}. ${batteryLine()}. " +
                (if (unread.isEmpty()) "ما عندك إشعارات جديدة." else "عندك ${Ar.num(unread.size)} إشعارات جديدة" +
                    (if (senders.isNotEmpty()) "، أهمها من $senders." else ".")) +
                (if (rems.isNotEmpty()) " وعندك ${Ar.num(rems.size)} تذكيرات قادمة." else ""))
        }
    }

    // ------------------------------------------------------------------ الذكاء الاصطناعي
    private suspend fun chat(user: String, extra: String? = null, image: String? = null) {
        face.setMode(Mode.THINKING); status("جاري التفكير...")
        val reply = try {
            withContext(Dispatchers.IO) { GroqClient.chat(build(user, extra, image), vision = image != null) }
        } catch (e: IOException) { fail(e); return }
        val search = Parser.parse(reply).acts.firstOrNull { it.firstOrNull() == "search" }
        if (search != null) { webSearch(search.drop(1).joinToString(":").ifBlank { user }); return }
        val agent = Parser.parse(reply).acts.firstOrNull { it.firstOrNull() == "agent" }
        if (agent != null) { runAgent(agent.drop(1).joinToString(":").ifBlank { user }); return }
        history += "user" to user
        history += "assistant" to reply
        while (history.size > 12) history.removeAt(0)
        say(reply)
    }

    private suspend fun webSearch(query: String) {
        face.setMode(Mode.THINKING); status("جاري البحث...")
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", Config.searchPrompt()))
            .put(JSONObject().put("role", "user").put("content", query))
        val reply = try {
            withContext(Dispatchers.IO) { GroqClient.search(msgs) }
        } catch (e: IOException) { fail(e); return }
        history += "user" to query
        history += "assistant" to reply
        while (history.size > 12) history.removeAt(0)
        say(reply)
    }

    private fun build(user: String, extra: String?, image: String?): JSONArray {
        val a = JSONArray()
        a.put(JSONObject().put("role", "system").put("content", Config.systemPrompt()))
        for ((r, c) in history) a.put(JSONObject().put("role", r).put("content", c))
        val text = if (extra != null) "$user\n\n[$extra]" else user
        val content: Any = if (image == null) text else JSONArray()
            .put(JSONObject().put("type", "text")
                .put("text", "$text\n[هذه صورة التقطتها الآن بكاميرا الهاتف. أجيبي عن سؤاله بناءً عليها بإيجاز.]"))
            .put(JSONObject().put("type", "image_url")
                .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$image")))
        a.put(JSONObject().put("role", "user").put("content", content))
        return a
    }

    // ------------------------------------------------------------------ النطق والتنفيذ
    private suspend fun say(raw: String, local: Boolean = false, show: Boolean = true) {
        val out = Parser.parse(raw)
        runActs(out.acts)
        val shown = out.segs.joinToString(" ") { it.text }
        if (show && shown.isNotBlank()) onReply?.invoke(shown)
        if (!speakEnabled) { status(idleStatus()); return }
        val cloud = !local && isOnline()
        status("جاري النطق...")
        val job = scope.launch { speaker.speak(out.segs, cloud) }
        speakJob = job
        try { job.join() } finally { job.cancel(); status(idleStatus()) }
    }

    private fun runActs(acts: List<List<String>>) {
        for (a in acts) when (a.firstOrNull()) {
            "flash" -> Phone.torch(ctx, a.getOrNull(1) == "on")
            "timer" -> a.getOrNull(1)?.trim()?.toLongOrNull()?.let { RoseAlarms.add(ctx, System.currentTimeMillis() + it * 1000, "المؤقت") }
            "alarm" -> {
                val h = a.getOrNull(1)?.trim()?.toIntOrNull()
                val m = a.getOrNull(2)?.trim()?.toIntOrNull()
                if (h != null && m in 0..59 && h in 0..23) RoseAlarms.add(ctx, RoseAlarms.nextTime(h, m!!, false), "المنبه")
            }
            "note" -> a.drop(1).joinToString(":").trim().takeIf { it.isNotEmpty() }?.let { Notes.addNote(it) }
            "remind" -> {
                val s = a.getOrNull(1)?.trim()?.toLongOrNull()
                val t = a.drop(2).joinToString(":").trim().ifEmpty { "تذكير" }
                if (s != null && s > 0) Notes.addReminder(ctx, s, t)
            }
        }
    }

    fun destroy() { stop(); eye.close(); speaker.shutdown() }
}
