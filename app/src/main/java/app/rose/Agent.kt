package app.rose

import android.accessibilityservice.AccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** وكيل تنفيذ المهام: يقرأ الشاشة، يسأل النموذج عن الخطوة التالية، وينفذها (حتى 7 خطوات). */
object Agent {
    private const val SYS = """You control an Android phone through accessibility. You are given a goal, the foreground app and the visible screen text (clickable items are marked [زر]).
Reply with ONE JSON object only, no other text: {"a":"click|type|scroll_down|scroll_up|back|home|open|wait|done","t":"text","say":"short Arabic message"}.
- click: t = exact visible text of the item to press. For lists of videos/results use t="first_result".
- type: t = text to type in the focused input.
- open: t = app name.
- done: when the goal is achieved (or impossible); put a short friendly Arabic sentence in say.
Prefer the fewest steps. Never repeat a failed action; try another approach."""

    suspend fun run(goal: String, onStep: (String) -> Unit): String {
        val acc = RoseAccess.inst ?: return "فعّل خدمة الوصول من إعدادات روز حتى أقدر أتحكم بالشاشة."
        val hist = StringBuilder()
        repeat(7) { step ->
            onStep("جاري التنفيذ... (${step + 1})")
            delay(1300)
            val screen = withContext(Dispatchers.Main) { acc.readScreen(1800) }
            val msgs = JSONArray()
                .put(JSONObject().put("role", "system").put("content", SYS))
                .put(JSONObject().put("role", "user").put("content",
                    "Goal: $goal\nForeground app: ${RoseAccess.lastApp}\nPrevious actions: ${hist.ifEmpty { "none" }}\nScreen:\n$screen"))
            val reply = withContext(Dispatchers.IO) { GroqClient.chat(msgs, false, 350) }
            val j = try { JSONObject(Regex("\\{[\\s\\S]*\\}").find(reply)?.value ?: "") } catch (e: Exception) { null }
                ?: return "ما فهمت الخطوة التالية."
            val a = j.optString("a"); val t = j.optString("t")
            if (a == "done") return j.optString("say").ifBlank { "تم." }
            val ok = withContext(Dispatchers.Main) {
                when (a) {
                    "click" -> acc.clickText(t) || (t == "first_result" && acc.clickFirstResult()) || acc.clickFirstResult().takeIf { t == "first_result" } == true
                    "type" -> acc.typeText(t)
                    "scroll_down" -> acc.scroll(true)
                    "scroll_up" -> acc.scroll(false)
                    "back" -> acc.global(AccessibilityService.GLOBAL_ACTION_BACK)
                    "home" -> acc.global(AccessibilityService.GLOBAL_ACTION_HOME)
                    "open" -> Actions.openApp(Prefs.app, t) != null
                    else -> true
                }
            }
            hist.append("$a($t)=${if (ok) "ok" else "failed"}; ")
        }
        return "حاولت قدر ما أقدر. قل لي إذا تبيني أكمل."
    }
}
