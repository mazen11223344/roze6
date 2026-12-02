package app.rose

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.system.exitProcess

class RoseApp : Application() {
    companion object { @Volatile var fg = 0 }   // عدد شاشات روز الظاهرة الآن
    private val h = Handler(Looper.getMainLooper())

    private fun processName(): String = try { File("/proc/self/cmdline").readText().trim('\u0000') } catch (e: Exception) { "" }

    override fun onCreate() {
        super.onCreate()
        if (processName().endsWith(":crash")) return      // عملية تقرير الأعطال: لا تهيئة

        // أي انهيار: احفظ السبب وافتح شاشة التقرير بدل رسالة "يستمر التطبيق في التوقف"
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
                File(filesDir, "crash.txt").writeText("Thread: ${t.name}\n$sw")
                startActivity(Intent(this, CrashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                Thread.sleep(500)
            } catch (x: Throwable) { }
            android.os.Process.killProcess(android.os.Process.myPid())
            exitProcess(10)
        }

        Prefs.init(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { fg++; notifyFg() }
            override fun onActivityPaused(a: Activity) { fg--; notifyFg() }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    private fun notifyFg() {
        h.removeCallbacksAndMessages(null)
        h.postDelayed({ RoseService.instance?.onForeground(fg > 0) }, 500)
    }
}
