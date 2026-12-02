package app.rose

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope

/** وجه روز (الشاشة الرئيسية). لا إعدادات هنا. يوفر الشحن: يطفئ نفسه عند الخمول أو في الجيب أو بأمر النوم. */
class MainActivity : AppCompatActivity() {
    private lateinit var face: FaceView
    private lateinit var mic: ImageButton
    private lateinit var statusView: TextView
    private lateinit var brain: RoseBrain
    private val ui = Handler(Looper.getMainLooper())
    private val keys = mutableSetOf<Int>()
    private var boostUntil = 0L
    private var lastInteract = System.currentTimeMillis()
    private var sleeping = false
    private var pocketSleep = false
    private val tick = object : Runnable {
        override fun run() { applyScreenPolicy(); ui.postDelayed(this, 15_000) }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)

        face = FaceView(this)
        val d = resources.displayMetrics.density
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(face, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        statusView = TextView(this).apply {
            setTextColor(0xFF86D7FF.toInt()); alpha = .75f; textSize = 16f; gravity = Gravity.CENTER
        }
        root.addView(statusView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (22 * d).toInt() })

        val pv = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            visibility = View.GONE; clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 24 * d) }
            }
        }
        root.addView(pv, FrameLayout.LayoutParams((240 * d).toInt(), (180 * d).toInt(), Gravity.TOP or Gravity.END)
            .apply { setMargins(0, (20 * d).toInt(), (24 * d).toInt(), 0) })

        mic = ImageButton(this).apply {
            setImageResource(R.drawable.ic_mic)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x3386D7FF) }
            alpha = .7f
        }
        root.addView(mic, FrameLayout.LayoutParams((84 * d).toInt(), (84 * d).toInt(), Gravity.BOTTOM or Gravity.END)
            .apply { setMargins(0, 0, (28 * d).toInt(), (22 * d).toInt()) })
        setContentView(root)

        val eye = CameraEye(applicationContext, this).also {
            it.previewView = pv
            it.onVisibility = { v -> pv.visibility = if (v) View.VISIBLE else View.GONE }
        }
        brain = RoseBrain(applicationContext, lifecycleScope, face, eye)
        brain.onMode = { ptt -> mic.visibility = if (ptt && !sleeping) View.VISIBLE else View.GONE }
        brain.onStatus = { s -> if (!sleeping) statusView.text = s; if (s.startsWith("جاري")) lastInteract = System.currentTimeMillis() }
        brain.onActive = { lastInteract = System.currentTimeMillis() }
        mic.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.alpha = 1f; v.scaleX = 1.15f; v.scaleY = 1.15f; boost(); brain.holdDown() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.alpha = .7f; v.scaleX = 1f; v.scaleY = 1f; brain.holdUp() }
            }
            true
        }

        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { boost(); brain.touch(); return true }
            override fun onLongPress(e: MotionEvent) { brain.setPushToTalk(!brain.pushToTalk, restart = true) }
        })
        face.setOnTouchListener { _, e -> gd.onTouchEvent(e) }

        try { startForegroundService(Intent(this, RoseService::class.java)) } catch (e: Exception) { }
    }

    // ------------------------------------------------------------------ توفير الطاقة
    private fun keepOnWanted(): Boolean = !sleeping && !Pocket.active && when (Prefs.str("keep_mode", "charging")) {
        "always" -> true
        "never" -> false
        else -> Phone.battery(this).charging          // الافتراضي: مضاءة فقط أثناء الشحن
    }

    @Suppress("DEPRECATION")
    private fun applyScreenPolicy() {
        if (keepOnWanted()) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val a = window.attributes
        a.screenBrightness = when {
            sleeping -> 0.01f
            System.currentTimeMillis() < boostUntil -> -1f
            else -> Quiet.brightness()
        }
        window.attributes = a
        // نوم تلقائي عند الخمول (إلا في وضع «مضاءة دائماً»)
        val idleMin = Prefs.int("idle_min", 5)
        if (!sleeping && idleMin > 0 && Prefs.str("keep_mode", "charging") != "always" &&
            System.currentTimeMillis() - lastInteract > idleMin * 60_000L) enterSleep(false)
    }

    private fun enterSleep(pocket: Boolean) {
        if (sleeping) return
        sleeping = true; pocketSleep = pocket
        brain.stop()
        face.visibility = View.INVISIBLE; statusView.text = ""; mic.visibility = View.GONE
        applyScreenPolicy()
    }

    private fun exitSleep() {
        if (!sleeping) return
        sleeping = false; pocketSleep = false
        lastInteract = System.currentTimeMillis()
        face.visibility = View.VISIBLE
        brain.reloadSettings()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) brain.start()
        applyScreenPolicy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastInteract = System.currentTimeMillis()
        if (RoseAlarms.isRinging()) RoseAlarms.stopRing()
        if (sleeping) { if (ev.actionMasked == MotionEvent.ACTION_DOWN) exitSleep(); return true }
        return super.dispatchTouchEvent(ev)
    }

    // زر الكاميرا الجانبي في سوني: اضغط = ابدأ الاستماع، ارفع = أرسل
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_CAMERA || keyCode == KeyEvent.KEYCODE_FOCUS) {
            if (event.repeatCount == 0) {
                if (sleeping) exitSleep()
                if (keys.isEmpty()) { boost(); brain.holdDown() }
                keys.add(keyCode)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_CAMERA || keyCode == KeyEvent.KEYCODE_FOCUS) {
            keys.remove(keyCode)
            if (keys.isEmpty()) brain.holdUp()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        hideUi()
        sleeping = false; pocketSleep = false; face.visibility = View.VISIBLE
        lastInteract = System.currentTimeMillis()
        Sleep.listener = { runOnUiThread { enterSleep(false) } }
        Pocket.listener = { on -> runOnUiThread { if (on) enterSleep(true) else if (pocketSleep) exitSleep() } }
        applyScreenPolicy(); ui.postDelayed(tick, 15_000)
        brain.reloadSettings()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) brain.start()
        else statusView.text = "افتح روز من قائمة التطبيقات وأعطني إذن الميكروفون"
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(tick); keys.clear(); brain.stop()
        Sleep.listener = null; Pocket.listener = null
    }

    override fun onDestroy() { super.onDestroy(); brain.destroy() }

    private fun boost() {
        boostUntil = System.currentTimeMillis() + 15_000
        applyScreenPolicy()
        ui.postDelayed({ applyScreenPolicy() }, 15_500)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) hideUi() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* روز هي الشاشة الرئيسية */ }

    @Suppress("DEPRECATION")
    private fun hideUi() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
}
