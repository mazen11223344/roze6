package app.rose

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** منبهات روز: تُجدوَل عبر AlarmManager.setAlarmClock فيمكن تعديلها وإلغاؤها وعرضها بالصوت. */
object RoseAlarms {
    data class A(val id: Int, val at: Long, val label: String)

    private fun sp() = Prefs.app.getSharedPreferences("alarms", Context.MODE_PRIVATE)
    private var player: MediaPlayer? = null
    private val ui = Handler(Looper.getMainLooper())

    @Synchronized fun list(): List<A> {
        val out = mutableListOf<A>()
        try {
            val a = JSONArray(sp().getString("l", "[]"))
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); out += A(o.getInt("i"), o.getLong("a"), o.getString("t")) }
        } catch (e: Exception) { }
        return out.sortedBy { it.at }
    }

    @Synchronized private fun save(l: List<A>) {
        val a = JSONArray(); l.forEach { a.put(JSONObject().put("i", it.id).put("a", it.at).put("t", it.label)) }
        sp().edit().putString("l", a.toString()).apply()
    }

    private fun pi(c: Context, id: Int, label: String) = PendingIntent.getBroadcast(c, 5000 + id,
        Intent(c, AlarmReceiver::class.java).setAction("app.rose.ALARM").putExtra("id", id).putExtra("label", label), PendingIntent.FLAG_UPDATE_CURRENT)

    private fun schedule(c: Context, a: A) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val show = PendingIntent.getActivity(c, 0, Intent(c, ChatActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(a.at, show), pi(c, a.id, a.label))
    }

    private fun unschedule(c: Context, a: A) {
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi(c, a.id, a.label))
    }

    @Synchronized fun add(c: Context, at: Long, label: String): A {
        val id = sp().getInt("nid", 1); sp().edit().putInt("nid", id + 1).apply()
        val a = A(id, at, label); save(list() + a); schedule(c, a); return a
    }

    @Synchronized fun cancel(c: Context, a: A) { unschedule(c, a); save(list().filter { it.id != a.id }) }
    @Synchronized fun cancelAll(c: Context) { list().forEach { unschedule(c, it) }; save(emptyList()) }
    @Synchronized fun remove(id: Int) { save(list().filter { it.id != id }) }

    @Synchronized fun edit(c: Context, a: A, newAt: Long): A {
        unschedule(c, a)
        val n = A(a.id, newAt, a.label)
        save(list().filter { it.id != a.id } + n); schedule(c, n); return n
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (a in list()) if (a.at > now) schedule(c, a) else remove(a.id)
    }

    fun nextTime(h: Int, m: Int, amb: Boolean): Long {
        val now = System.currentTimeMillis()
        val hs = if (amb && h in 1..12) listOf(h % 12, h % 12 + 12) else listOf(h)
        return hs.map { hh ->
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hh); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= now) add(Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis
        }.minOrNull() ?: now
    }

    fun words(a: A): String {
        val c = Calendar.getInstance().apply { timeInMillis = a.at }
        return Actions.timeWords(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)).replace("الساعة الآن", "الساعة")
    }

    // ---------- الرنين
    fun isRinging() = player != null

    fun ring(c: Context) {
        stopRing()
        try {
            val mp = MediaPlayer()
            mp.setDataSource(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            mp.isLooping = true; mp.prepare(); mp.start(); player = mp
            ui.postDelayed({ stopRing() }, 60_000)
        } catch (e: Exception) { player = null }
    }

    fun stopRing() {
        try { player?.stop(); player?.release() } catch (e: Exception) { }
        player = null
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getIntExtra("id", -1)
        val label = i.getStringExtra("label") ?: "منبه"
        RoseAlarms.remove(id)
        RoseAlarms.ring(c)
        Events.post("[surprised] $label! حان الوقت.", 600_000L)
        Events.wake(c)
    }
}
