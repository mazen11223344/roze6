package app.rose

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.max

/** صور وأدوات تحويل مشتركة */
object Img {
    fun toBase64(bmp0: Bitmap, rot: Int = 0): String {
        val scale = 896f / max(bmp0.width, bmp0.height)
        val m = Matrix().apply { postRotate(rot.toFloat()); if (scale < 1f) postScale(scale, scale) }
        val bmp = Bitmap.createBitmap(bmp0, 0, 0, bmp0.width, bmp0.height, m, true)
        val o = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 80, o)
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }

    /** صورة من المعرض -> (Base64, صورة مصغرة) */
    fun fromUri(ctx: Context, uri: Uri): Pair<String, Bitmap>? = try {
        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        if (bmp == null) null else Pair(toBase64(bmp), Bitmap.createScaledBitmap(bmp, 112, 112 * bmp.height / max(bmp.width, 1), true))
    } catch (e: Exception) { null }
}

/**
 * "عين" روز: الكاميرا تبقى مفتوحة (مع معاينة حية) بعد أول طلب، فتلتقط فوراً كلما طلبت رؤية شيء آخر،
 * وتُغلق تلقائياً بعد فترة خمول (قابلة للضبط) أو بأمر «اغلقي الكاميرا».
 */
class CameraEye(private val ctx: Context, private val owner: LifecycleOwner) {
    private val bg = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    var previewView: PreviewView? = null
    var onVisibility: ((Boolean) -> Unit)? = null

    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var openFront: Boolean? = null
    private val idleClose = Runnable { close() }

    val isOpen get() = imageCapture != null

    private suspend fun provider(): ProcessCameraProvider? = suspendCancellableCoroutine { c ->
        val f = ProcessCameraProvider.getInstance(ctx)
        f.addListener({ c.resume(try { f.get() } catch (e: Exception) { null }) }, ContextCompat.getMainExecutor(ctx))
    }

    private fun touchIdle() {
        ui.removeCallbacks(idleClose)
        val s = Prefs.int("cam_idle", 90)
        if (s > 0) ui.postDelayed(idleClose, s * 1000L)
    }

    @Suppress("DEPRECATION")
    private suspend fun ensureOpen(): ImageCapture? {
        val front = Prefs.bool("cam_front", false)
        if (imageCapture != null && openFront == front) { touchIdle(); return imageCapture }
        val p = provider ?: provider()?.also { provider = it } ?: return null
        val ic = try {
            withContext(Dispatchers.Main) {
                p.unbindAll()
                val uses = mutableListOf<UseCase>()
                previewView?.let { pv ->
                    onVisibility?.invoke(true)
                    uses += Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                }
                val ic = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setTargetResolution(Size(1280, 960)).build()
                uses += ic
                p.bindToLifecycle(owner, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA,
                    *uses.toTypedArray())
                ic
            }
        } catch (e: Exception) { onVisibility?.invoke(false); return null }
        imageCapture = ic; openFront = front
        delay(1300)    // ضبط الإضاءة والتركيز (عند أول فتح فقط)
        touchIdle()
        return ic
    }

    /** يفتح الكاميرا ويبقيها مفتوحة */
    suspend fun open(): Boolean = ensureOpen() != null

    /** يلتقط صورة (Base64 JPEG) والكاميرا تبقى مفتوحة */
    suspend fun capture(): String? {
        val ic = ensureOpen() ?: return null
        return suspendCancellableCoroutine { c ->
            ic.takePicture(bg, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining()); buf.get(bytes)
                    val rot = image.imageInfo.rotationDegrees
                    image.close()
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })
                    c.resume(if (bmp == null) null else Img.toBase64(bmp, rot))
                }
                override fun onError(e: ImageCaptureException) { c.resume(null) }
            })
            touchIdle()
        }
    }

    fun close() {
        ui.removeCallbacks(idleClose)
        ui.post {
            try { provider?.unbindAll() } catch (e: Exception) { }
            imageCapture = null; openFront = null
            onVisibility?.invoke(false)
        }
    }
}
