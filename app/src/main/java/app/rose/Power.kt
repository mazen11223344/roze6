package app.rose

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context

class RoseAdmin : DeviceAdminReceiver()

object Power {
    fun component(c: Context) = ComponentName(c, RoseAdmin::class.java)
    private fun dpm(c: Context) = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    fun adminActive(c: Context): Boolean = try { dpm(c).isAdminActive(component(c)) } catch (e: Exception) { false }
    /** يطفئ الشاشة فعلياً (يتطلب تفعيل «مدير الجهاز» مرة واحدة من الإعدادات) */
    fun lockNow(c: Context): Boolean = try { if (adminActive(c)) { dpm(c).lockNow(); true } else false } catch (e: Exception) { false }
}

/** وضع الجيب: الحساس القريب مغطى = إيقاف الاستماع وإطفاء الشاشة */
object Pocket {
    @Volatile var active = false
    var listener: ((Boolean) -> Unit)? = null
    fun set(on: Boolean) {
        if (active == on) return
        active = on
        listener?.invoke(on)
        RoseService.instance?.onPocket(on)
    }
}

/** وضع النوم: «تصبحين على خير» أو الخمول الطويل */
object Sleep {
    var listener: (() -> Unit)? = null
    fun enter(c: Context) {
        RoseService.instance?.hideOverlay()
        if (!Power.lockNow(c)) listener?.invoke()
    }
}
