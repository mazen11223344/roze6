package app.rose

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * شاشة الشات (تُفتح من أيقونة التطبيق): تنسيق ChatGPT — رسائل المستخدم في بطاقات رمادية،
 * وردود روز نصاً مفتوحاً مع شارة خضراء، سجل محادثات في القائمة الجانبية، وشريط إدخال سفلي.
 */
class ChatActivity : AppCompatActivity() {
    private val BG = 0xFF0D1117.toInt()
    private val PANEL = 0xFF161B22.toInt()
    private val CARD = 0xFF2A2F36.toInt()
    private val INPUT = 0xFF1B1F24.toInt()
    private val LINE = 0xFF30363D.toInt()
    private val TEXT = 0xFFE6EDF3.toInt()
    private val MUTED = 0xFF8B949E.toInt()
    private val GREEN = 0xFF10B981.toInt()

    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * dp).toInt()

    private lateinit var brain: RoseBrain
    private lateinit var drawer: DrawerLayout
    private lateinit var drawerList: LinearLayout
    private lateinit var rv: RecyclerView
    private lateinit var empty: View
    private lateinit var input: EditText
    private lateinit var action: ImageButton
    private lateinit var statusView: TextView
    private lateinit var speakBtn: TextView
    private lateinit var titleView: TextView
    private val adapter = Adapter()
    private var chat = ChatStore.create()
    private var listening = false
    private var pendingB64: String? = null
    private lateinit var chipRow: LinearLayout
    private lateinit var thumb: ImageView
    private val pick = registerForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) attach(uri) }

    private fun shape(color: Int, r: Float, stroke: Int = 0, sc: Int = LINE) = GradientDrawable().apply {
        setColor(color); cornerRadius = r * dp; if (stroke > 0) setStroke(stroke, sc)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG; window.navigationBarColor = BG

        // ---------- الشريط العلوي ----------
        fun barBtn(t: String, onClick: () -> Unit) = TextView(this).apply {
            text = t; textSize = 22f; setTextColor(TEXT); gravity = Gravity.CENTER
            setPadding(px(14), 0, px(14), 0); setOnClickListener { onClick() }
        }
        titleView = TextView(this).apply { text = "روز"; textSize = 18f; setTextColor(TEXT); setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER_VERTICAL }
        speakBtn = barBtn("🔊") {
            val v = !Prefs.bool("chat_speak", false); Prefs.putBool("chat_speak", v); refreshSpeakBtn()
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(BG)
            addView(barBtn("☰") { refreshDrawer(); drawer.openDrawer(Gravity.START) }, LinearLayout.LayoutParams(-2, px(56)))
            addView(titleView, LinearLayout.LayoutParams(0, px(56), 1f))
            addView(speakBtn, LinearLayout.LayoutParams(-2, px(56)))
            addView(barBtn("☺") { startActivity(Intent(this@ChatActivity, MainActivity::class.java)) }, LinearLayout.LayoutParams(-2, px(56)))
            addView(barBtn("⚙") { startActivity(Intent(this@ChatActivity, SettingsActivity::class.java)) }, LinearLayout.LayoutParams(-2, px(56)))
        }
        refreshSpeakBtn()

        // ---------- الرسائل + الحالة الفارغة + معاينة الكاميرا ----------
        rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ChatActivity); adapter = this@ChatActivity.adapter
            setPadding(0, px(8), 0, px(8)); clipToPadding = false
        }
        empty = buildEmpty()
        val pv = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            visibility = View.GONE; clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 16 * dp) }
            }
        }
        val stack = FrameLayout(this).apply {
            addView(rv, FrameLayout.LayoutParams(-1, -1))
            addView(empty, FrameLayout.LayoutParams(-1, -1))
            addView(pv, FrameLayout.LayoutParams(px(150), px(200), Gravity.TOP or Gravity.END).apply { setMargins(0, px(10), px(12), 0) })
        }

        statusView = TextView(this).apply { setTextColor(GREEN); textSize = 13f; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(0, px(4), 0, px(4)) }

        // ---------- شريط الإدخال ----------
        input = EditText(this).apply {
            hint = "اكتب رسالة لروز"; setHintTextColor(MUTED); setTextColor(TEXT); textSize = 16f
            background = null; maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
            setPadding(px(8), px(10), px(8), px(10))
        }
        action = ImageButton(this).apply {
            setImageResource(R.drawable.ic_mic_white); background = shape(GREEN, 20f)
            setOnClickListener { onAction() }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refreshAction() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        // زر رفع صورة + شريحة المعاينة
        val attachBtn = TextView(this).apply {
            text = "📎"; textSize = 22f; gravity = Gravity.CENTER; setPadding(0, 0, px(6), px(8))
            setOnClickListener { pick.launch("image/*") }
        }
        thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = shape(CARD, 10f); outlineProvider = ViewOutlineProvider.BACKGROUND }
        chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            addView(thumb, LinearLayout.LayoutParams(px(56), px(56)))
            addView(TextView(this@ChatActivity).apply { text = "صورة مرفقة — اكتب سؤالك عنها أو أرسلها مباشرة"; setTextColor(MUTED); textSize = 12f; setPadding(px(10), 0, px(10), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(this@ChatActivity).apply { text = "✕"; setTextColor(TEXT); textSize = 18f; setPadding(px(10), px(6), px(10), px(6)); setOnClickListener { clearAttach() } })
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
            background = shape(INPUT, 26f, px(1)); setPadding(px(14), px(4), px(6), px(4))
            addView(attachBtn, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = px(4) })
            addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            addView(action, LinearLayout.LayoutParams(px(40), px(40)).apply { bottomMargin = px(4) })
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            addView(topBar, LinearLayout.LayoutParams(-1, px(56)))
            addView(View(this@ChatActivity).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(-1, px(1)))
            addView(stack, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(statusView, LinearLayout.LayoutParams(-1, -2))
            addView(chipRow, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16), px(4), px(16), px(0)) })
            addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12), px(4), px(12), px(12)) })
        }

        // ---------- القائمة الجانبية: سجل المحادثات ----------
        drawerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val newBtn = TextView(this).apply {
            text = "✎  محادثة جديدة"; setTextColor(TEXT); textSize = 16f; setPadding(px(18), px(16), px(18), px(16))
            setOnClickListener { newChat(); drawer.closeDrawers() }
        }
        fun link(t: String, onClick: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(TEXT); textSize = 15f; setPadding(px(18), px(14), px(18), px(14)); setOnClickListener { onClick() }
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(PANEL)
            addView(TextView(this@ChatActivity).apply { text = "روز"; textSize = 20f; setTextColor(GREEN); setTypeface(typeface, Typeface.BOLD); setPadding(px(18), px(20), px(18), px(6)) })
            addView(newBtn)
            addView(TextView(this@ChatActivity).apply { text = "المحادثات السابقة"; textSize = 12f; setTextColor(MUTED); setPadding(px(18), px(12), px(18), px(4)) })
            addView(ScrollView(this@ChatActivity).apply { addView(drawerList) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(View(this@ChatActivity).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(-1, px(1)))
            addView(link("☺  وجه روز") { startActivity(Intent(this@ChatActivity, MainActivity::class.java)) })
            addView(link("⚙  الإعدادات") { startActivity(Intent(this@ChatActivity, SettingsActivity::class.java)) })
        }
        drawer = DrawerLayout(this).apply {
            addView(content, DrawerLayout.LayoutParams(-1, -1))
            addView(panel, DrawerLayout.LayoutParams(px(290), -1, Gravity.START))
        }
        setContentView(drawer)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        // ---------- العقل ----------
        val eye = CameraEye(applicationContext, this).also {
            it.previewView = pv
            it.onVisibility = { v -> pv.visibility = if (v) View.VISIBLE else View.GONE }
        }
        brain = RoseBrain(applicationContext, lifecycleScope, FaceView(this), eye)
        brain.onReply = { t -> setTyping(false); addMsg("assistant", t) }
        brain.onUser = { t -> addMsg("user", t) }
        brain.onStatus = { s -> onStatus(s) }

        refreshAction(); refreshEmpty()
        val last = ChatStore.list().firstOrNull()
        if (last != null && last.msgs.isNotEmpty()) openChat(last)

        try { startForegroundService(Intent(this, RoseService::class.java)) } catch (e: Exception) { Toast.makeText(this, "تعذر تشغيل الخدمة: ${e.message}", Toast.LENGTH_LONG).show() }
        try { askPermissionsOnce() } catch (e: Exception) { }
    }

    override fun onPause() { super.onPause(); brain.stop(); listening = false; refreshAction() }
    override fun onDestroy() { super.onDestroy(); brain.destroy() }

    // ------------------------------------------------------------------ منطق الواجهة
    private fun refreshSpeakBtn() { speakBtn.alpha = if (Prefs.bool("chat_speak", false)) 1f else .35f }

    private fun onAction() {
        val t = input.text.toString().trim()
        if (t.isNotEmpty() || pendingB64 != null) { send(t); return }
        if (listening) { brain.stopListening(); listening = false } else { listening = true; brain.listenOnce() }
        refreshAction()
    }

    private fun refreshAction() {
        val hasText = input.text.isNotBlank() || pendingB64 != null
        action.setImageResource(if (hasText) R.drawable.ic_send else R.drawable.ic_mic_white)
        action.background = shape(if (listening && !hasText) 0xFFEF4444.toInt() else GREEN, 20f)
    }

    private fun onStatus(s: String) {
        val busy = s == "جاري الاستماع..." || s == "جاري التفكير..." || s == "جاري النطق..." || s == "جاري البحث..." || s == "جاري التقاط الصورة..."
        statusView.visibility = if (busy) View.VISIBLE else View.GONE
        statusView.text = s
        setTyping(s == "جاري التفكير..." || s == "جاري البحث..." || s == "جاري التقاط الصورة...")
        if (s != "جاري الاستماع..." && listening) { listening = false; refreshAction() }
    }

    private fun setTyping(on: Boolean) {
        if (adapter.typing == on) return
        adapter.typing = on
        if (on) { adapter.notifyItemInserted(adapter.items.size); scrollEnd() } else adapter.notifyItemRemoved(adapter.items.size)
    }

    private fun send(text: String) {
        input.setText("")
        val img = pendingB64
        if (img != null) {
            addMsg("user", "🖼 " + text.ifBlank { "صورة" })
            clearAttach()
            brain.submitImage(text, img, Prefs.bool("chat_speak", false))
        } else {
            addMsg("user", text)
            brain.submit(text, Prefs.bool("chat_speak", false))
        }
    }

    private fun attach(uri: Uri) {
        val r = Img.fromUri(this, uri)
        if (r == null) { Toast.makeText(this, "تعذر قراءة الصورة", Toast.LENGTH_SHORT).show(); return }
        pendingB64 = r.first; thumb.setImageBitmap(r.second)
        chipRow.visibility = View.VISIBLE; refreshAction()
    }

    private fun clearAttach() { pendingB64 = null; chipRow.visibility = View.GONE; refreshAction() }

    private fun addMsg(role: String, text: String) {
        val m = ChatStore.Msg(role, text)
        chat.msgs += m
        chat.updated = System.currentTimeMillis()
        if (role == "user" && chat.title == "محادثة جديدة") chat.title = text.take(32)
        ChatStore.save(chat)
        adapter.items += m
        adapter.notifyItemInserted(adapter.items.size - 1)
        scrollEnd(); refreshEmpty(); titleView.text = chat.title.takeIf { it != "محادثة جديدة" } ?: "روز"
    }

    private fun scrollEnd() { rv.post { rv.scrollToPosition(adapter.itemCount - 1) } }
    private fun refreshEmpty() { empty.visibility = if (adapter.items.isEmpty() && !adapter.typing) View.VISIBLE else View.GONE }

    private fun newChat() {
        chat = ChatStore.create(); adapter.items.clear(); adapter.typing = false; adapter.notifyDataSetChanged()
        brain.setHistory(emptyList()); titleView.text = "روز"; refreshEmpty()
    }

    private fun openChat(c: ChatStore.Chat) {
        chat = c; adapter.items.clear(); adapter.items.addAll(c.msgs); adapter.typing = false; adapter.notifyDataSetChanged()
        brain.setHistory(c.msgs.map { it.role to it.text })
        titleView.text = c.title; refreshEmpty(); scrollEnd()
    }

    private fun refreshDrawer() {
        drawerList.removeAllViews()
        for (c in ChatStore.list()) {
            drawerList.addView(TextView(this).apply {
                text = c.title; setTextColor(if (c.id == chat.id) GREEN else TEXT); textSize = 15f; maxLines = 1
                setPadding(px(18), px(12), px(18), px(12))
                setOnClickListener { openChat(c); drawer.closeDrawers() }
                setOnLongClickListener {
                    ChatStore.delete(c.id); if (c.id == chat.id) newChat(); refreshDrawer(); true
                }
            })
        }
        if (drawerList.childCount == 0) drawerList.addView(TextView(this).apply { text = "لا توجد محادثات بعد"; setTextColor(MUTED); setPadding(px(18), px(12), px(18), px(12)) })
        drawerList.addView(TextView(this).apply { text = "اضغط مطولاً على محادثة لحذفها"; textSize = 11f; setTextColor(MUTED); setPadding(px(18), px(12), px(18), px(12)) })
    }

    private fun buildEmpty(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(px(24), 0, px(24), px(40)) }
        col.addView(TextView(this).apply {
            text = "ر"; textSize = 30f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
            background = shape(GREEN, 36f)
        }, LinearLayout.LayoutParams(px(72), px(72)))
        col.addView(TextView(this).apply { text = "كيف أقدر أساعدك؟"; textSize = 22f; setTextColor(TEXT); gravity = Gravity.CENTER; setPadding(0, px(18), 0, px(18)) })
        for (s in listOf("ما الجديد؟", "شغلي الفلاش", "ماذا ترين؟", "افتحي يوتيوب", "ابحثي عن أخبار اليوم")) {
            col.addView(TextView(this).apply {
                text = s; setTextColor(TEXT); textSize = 15f; gravity = Gravity.CENTER
                background = shape(Color.TRANSPARENT, 18f, px(1)); setPadding(px(18), px(10), px(18), px(10))
                setOnClickListener { send(s) }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(8) })
        }
        return ScrollView(this).apply { addView(col, FrameLayout.LayoutParams(-1, -2)); isFillViewport = true }
    }

    private fun askPermissionsOnce() {
        val sp = getSharedPreferences("rose_ui", Context.MODE_PRIVATE)
        val need = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        val n = sp.getInt("perm_asks", 0)
        if (need.isEmpty() || n >= 3) return
        sp.edit().putInt("perm_asks", n + 1).apply()
        ActivityCompat.requestPermissions(this, need.toTypedArray(), 9)
    }

    // ------------------------------------------------------------------ المحوّل
    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        val items = ArrayList<ChatStore.Msg>()
        var typing = false
        override fun getItemCount() = items.size + if (typing) 1 else 0
        override fun getItemViewType(p: Int) = if (p >= items.size) 2 else if (items[p].role == "user") 0 else 1

        private fun body(t: String, color: Int) = TextView(this@ChatActivity).apply {
            text = t; setTextColor(color); textSize = 16f; setLineSpacing(0f, 1.25f); setTextIsSelectable(true)
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START; textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val row = LinearLayout(this@ChatActivity).apply {
                orientation = LinearLayout.HORIZONTAL; layoutParams = RecyclerView.LayoutParams(-1, -2); setPadding(px(14), px(8), px(14), px(8))
            }
            if (type == 0) {
                row.gravity = Gravity.END
                row.addView(body("", TEXT).apply { background = shape(CARD, 20f); setPadding(px(16), px(10), px(16), px(10)) },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(56) })
            } else {
                row.gravity = Gravity.START
                row.addView(TextView(this@ChatActivity).apply {
                    text = "ر"; setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
                    background = shape(GREEN, 14f)
                }, LinearLayout.LayoutParams(px(28), px(28)).apply { marginEnd = px(10); topMargin = px(2) })
                row.addView(body("", TEXT), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(24) })
            }
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val row = h.itemView as LinearLayout
            val tv = row.getChildAt(row.childCount - 1) as TextView
            if (p >= items.size) { tv.text = "● ● ●"; tv.setTextColor(MUTED) }
            else { tv.text = items[p].text; tv.setTextColor(TEXT) }
        }
    }
}
