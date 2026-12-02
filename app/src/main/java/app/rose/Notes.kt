package app.rose

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** ملاحظات وتذكيرات محلية تعمل بدون إنترنت. */
object Notes {
    data class Rem(val id: Int, val text: String, val at: Long)

    private fun sp() = Prefs.app.getSharedPreferences("notes", Context.MODE_PRIVATE)

    @Synchronized fun notes(): List<String> {
        val out = mutableListOf<String>()
        try { val a = JSONArray(sp().getString("n", "[]")); for (i in 0 until a.length()) out += a.getString(i) } catch (e: Exception) { }
        return out
    }
    @Synchronized fun addNote(t: String) { val a = JSONArray(notes().takeLast(99) + t); sp().edit().putString("n", a.toString()).apply() }
    @Synchronized fun clearNotes() { sp().edit().remove("n").apply() }

    @Synchronized fun reminders(): List<Rem> {
        val out = mutableListOf<Rem>()
        try {
            val a = JSONArray(sp().getString("r", "[]"))
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); out += Rem(o.getInt("i"), o.getString("t"), o.getLong("a")) }
        } catch (e: Exception) { }
        return out.sortedBy { it.at }
    }
    @Synchronized private fun saveRems(l: List<Rem>) {
        val a = JSONArray(); l.forEach { a.put(JSONObject().put("i", it.id).put("t", it.text).put("a", it.at)) }
        sp().edit().putString("r", a.toString()).apply()
    }

    @Synchronized fun addReminder(c: Context, seconds: Long, text: String) {
        val id = sp().getInt("rid", 1); sp().edit().putInt("rid", id + 1).apply()
        val r = Rem(id, text, System.currentTimeMillis() + seconds * 1000)
        saveRems(reminders() + r)
        schedule(c, r)
    }

    @Synchronized fun remove(id: Int) { saveRems(reminders().filter { it.id != id }) }

    private fun schedule(c: Context, r: Rem) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(c, r.id,
            Intent(c, ReminderReceiver::class.java).setAction("app.rose.REMIND").putExtra("id", r.id).putExtra("text", r.text),
            PendingIntent.FLAG_UPDATE_CURRENT)
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (r in reminders()) {
            if (r.at <= now) { Events.post("[happy] تذكير: ${r.text}", 600_000L); remove(r.id) } else schedule(c, r)
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED) { Notes.rescheduleAll(c); RoseAlarms.rescheduleAll(c); return }
        val id = i.getIntExtra("id", -1)
        val text = i.getStringExtra("text") ?: "تذكير"
        Notes.remove(id)
        Events.post("[happy] تذكير: $text", 600_000L)
        Events.wake(c)
    }
}
