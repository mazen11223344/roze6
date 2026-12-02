package app.rose

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

data class Ev(val text: String, val time: Long = System.currentTimeMillis(), val ttl: Long = 90_000L)

/** قناة أحداث: الخدمة والمستقبلات ترسل (شحن، بطارية، تذكير...) وروز تنطقها بتعبير مناسب. */
object Events {
    val ch = Channel<Ev>(32, BufferOverflow.DROP_OLDEST)

    fun post(text: String, ttl: Long = 90_000L) { ch.trySend(Ev(text, ttl = ttl)) }

    fun showFace(c: Context) {
        try {
            c.startActivity(Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Exception) { }
    }

    /** يوقظ الشاشة ويُظهر الوجه (فوق القفل دون تجاوزه). */
    @Suppress("DEPRECATION")
    fun wake(c: Context) {
        if (Pocket.active) return          // في الجيب: لا توقظ الشاشة
        try {
            c.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "rose:wake")
                .acquire(8000)
        } catch (e: Exception) { }
        showFace(c)
    }
}
