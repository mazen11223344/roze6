package app.rose

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** سجل المحادثات المحلي: ملف JSON لكل محادثة. */
object ChatStore {
    data class Msg(val role: String, val text: String, val time: Long = System.currentTimeMillis())
    class Chat(val id: String, var title: String = "محادثة جديدة", var updated: Long = System.currentTimeMillis(),
               val msgs: MutableList<Msg> = mutableListOf())

    private fun dir() = File(Prefs.app.filesDir, "chats").also { it.mkdirs() }

    private fun read(f: File): Chat? = try {
        val o = JSONObject(f.readText())
        val c = Chat(o.getString("id"), o.getString("title"), o.getLong("updated"))
        val a = o.getJSONArray("msgs")
        for (i in 0 until a.length()) { val m = a.getJSONObject(i); c.msgs += Msg(m.getString("r"), m.getString("t"), m.getLong("m")) }
        c
    } catch (e: Exception) { null }

    fun list(): List<Chat> = dir().listFiles()?.mapNotNull { read(it) }?.sortedByDescending { it.updated } ?: emptyList()

    fun save(c: Chat) {
        val a = JSONArray()
        c.msgs.forEach { a.put(JSONObject().put("r", it.role).put("t", it.text).put("m", it.time)) }
        File(dir(), "${c.id}.json").writeText(JSONObject().put("id", c.id).put("title", c.title).put("updated", c.updated).put("msgs", a).toString())
    }

    fun delete(id: String) { File(dir(), "$id.json").delete() }
    fun create() = Chat(System.currentTimeMillis().toString())
}
