package app.rose

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** شاشة تقرير الأعطال: تعمل في عملية منفصلة وتعرض سبب التوقف لتنسخه وترسله. */
class CrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val trace = try { File(filesDir, "crash.txt").readText() } catch (e: Exception) { "لا يوجد تقرير" }
        val d = resources.displayMetrics.density
        val p = (14 * d).toInt()

        val title = TextView(this).apply {
            text = "روز توقفت — هذا تقرير الخطأ"; setTextColor(0xFF86D7FF.toInt()); textSize = 18f; setPadding(p, p, p, p / 2)
        }
        val tv = TextView(this).apply {
            text = trace; textSize = 11f; setTextIsSelectable(true); setTextColor(Color.WHITE)
            typeface = Typeface.MONOSPACE; setPadding(p, p / 2, p, p)
            textDirection = View.TEXT_DIRECTION_LTR
        }
        val copy = Button(this).apply {
            text = "نسخ التقرير"
            setOnClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("crash", trace))
                Toast.makeText(this@CrashActivity, "تم النسخ، الصقه في المحادثة", Toast.LENGTH_SHORT).show()
            }
        }
        val share = Button(this).apply {
            text = "مشاركة"
            setOnClickListener {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, trace), "مشاركة التقرير"))
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(copy, LinearLayout.LayoutParams(0, -2, 1f)); addView(share, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK)
            addView(title); addView(row, LinearLayout.LayoutParams(-1, -2))
            addView(ScrollView(this@CrashActivity).apply { addView(tv) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(col)
    }
}
