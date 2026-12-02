package app.rose

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

enum class Emotion { NEUTRAL, HAPPY, SAD, SURPRISED, ANGRY, THINKING, LAUGH, LOVE, SLEEPY, CRY }
enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

/** وجه روز (أكبر): عينان مربعتان مستديرتان + فم منحني، وتعابير: ضحك، حب، نعاس، بكاء، غضب... */
class FaceView(context: Context) : View(context) {

    @Volatile private var emotion = Emotion.NEUTRAL
    @Volatile private var mode = Mode.IDLE
    @Volatile private var ext = 0f
    @Volatile private var mic = 0f

    fun setEmotion(e: Emotion) { emotion = e }
    fun setMode(m: Mode) { mode = m }
    fun setMouthLevel(v: Float) { ext = v.coerceIn(0f, 1f) }
    fun setMicLevel(v: Float) { mic = v.coerceIn(0f, 1f) }

    private companion object {
        const val EW = 0; const val EH = 1; const val TILT = 2; const val LX = 3; const val LY = 4
        const val SM = 5; const val MW = 6; const val OPEN = 7; const val ARC = 8; const val HEART = 9; const val TEAR = 10
        const val N = 11
        const val S = 1.35f                       // تكبير الوجه
        val COLOR = 0xFF86D7FF.toInt()
        val PINK = 0xFFFF8FB8.toInt()
        // عرض، ارتفاع، ميل، نظرة س، نظرة ص، ابتسامة، عرض الفم، فتح الفم، عيون ^^، عيون قلب، دموع
        val POSES = mapOf(
            Emotion.NEUTRAL to floatArrayOf(1f, 1f, 0f, 0f, 0f, .35f, 1f, 0f, 0f, 0f, 0f),
            Emotion.HAPPY to floatArrayOf(1.05f, .6f, 0f, 0f, 0f, .95f, 1.2f, 0f, 0f, 0f, 0f),
            Emotion.SAD to floatArrayOf(.95f, .95f, 12f, 0f, .5f, -.5f, .8f, 0f, 0f, 0f, 0f),
            Emotion.SURPRISED to floatArrayOf(1.1f, 1.25f, 0f, 0f, -.2f, 0f, .5f, .55f, 0f, 0f, 0f),
            Emotion.ANGRY to floatArrayOf(1.05f, .7f, -14f, 0f, .1f, -.25f, .9f, 0f, 0f, 0f, 0f),
            Emotion.THINKING to floatArrayOf(.95f, .95f, 0f, .7f, -1f, 0f, .55f, 0f, 0f, 0f, 0f),
            Emotion.LAUGH to floatArrayOf(1.05f, 1f, 0f, 0f, 0f, 1f, 1.3f, .5f, 1f, 0f, 0f),
            Emotion.LOVE to floatArrayOf(1.1f, 1.1f, 0f, 0f, 0f, .9f, 1.1f, .1f, 0f, 1f, 0f),
            Emotion.SLEEPY to floatArrayOf(1f, .28f, 0f, 0f, .4f, .1f, .7f, 0f, 0f, 0f, 0f),
            Emotion.CRY to floatArrayOf(.95f, .95f, 12f, 0f, .5f, -.6f, .8f, 0f, 0f, 0f, 1f)
        )
        val LISTEN = floatArrayOf(1.08f, 1.1f, 0f, 0f, 0f, .3f, 1f, 0f, 0f, 0f, 0f)
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val cur = POSES.getValue(Emotion.NEUTRAL).copyOf()
    private var last = 0L
    private var t = 0f
    private var openNow = 0f
    private var blinkT = -1f
    private var nextBlink = 3f

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.05f)
        last = now; t += dt

        val m = mode; val e = emotion
        val listening = m == Mode.LISTENING && e == Emotion.NEUTRAL
        val tgt = when {
            m == Mode.THINKING -> POSES.getValue(Emotion.THINKING)
            listening -> LISTEN
            else -> POSES.getValue(e)
        }.copyOf()
        if (listening) {
            tgt[LX] = sin(t * 1.3f) * .55f
            tgt[EW] *= 1f + mic * .2f; tgt[EH] *= 1f + mic * .2f
        } else if (m == Mode.IDLE && e == Emotion.NEUTRAL) {
            tgt[LX] += sin(t * .5f) * .15f
            tgt[EH] *= 1f + .02f * sin(t * 1.7f)
        }
        if (e == Emotion.LAUGH && m != Mode.THINKING) tgt[LY] += sin(t * 18f) * .12f      // اهتزاز الضحك
        if (e == Emotion.SLEEPY) tgt[LY] += sin(t * 1.1f) * .08f                           // تنفس بطيء
        val k = 1f - exp(-dt * 11f)
        for (i in 0 until N) cur[i] += (tgt[i] - cur[i]) * k

        ext *= exp(-dt * 7f)
        var want = max(cur[OPEN], if (m == Mode.SPEAKING) ext else 0f)
        if (e == Emotion.LAUGH && m != Mode.THINKING) want = max(want, .35f + .25f * sin(t * 16f))
        openNow += (want - openNow) * (1f - exp(-dt * (if (want > openNow) 32f else 16f)))

        if (blinkT < 0f) {
            nextBlink -= dt
            if (nextBlink <= 0f) blinkT = 0f
        } else {
            blinkT += dt / 0.16f
            if (blinkT >= 1f) { blinkT = -1f; nextBlink = 2.5f + Random.nextFloat() * 3f }
        }
        val blink = if (blinkT < 0f) 1f else 1f - 0.92f * sin(PI.toFloat() * blinkT)

        val h = height.toFloat(); val cx = width / 2f
        canvas.drawColor(Color.BLACK)
        val ew = .17f * h * S * cur[EW]
        val eh = .17f * h * S * cur[EH] * blink
        val gap = .2f * h * S
        val ey = .43f * h + cur[LY] * .04f * h
        val dx = cur[LX] * .035f * h
        eye(canvas, cx - gap + dx, ey, ew, eh, -cur[TILT])
        eye(canvas, cx + gap + dx, ey, ew, eh, cur[TILT])
        if (cur[TEAR] > .05f) tears(canvas, cx, gap, dx, ey, eh, ew, h)
        mouth(canvas, cx + dx * .5f, .64f * h + cur[LY] * .02f * h, h)
        postInvalidateOnAnimation()
    }

    private fun eye(c: Canvas, x: Float, y: Float, w: Float, hh: Float, rot: Float) {
        c.save(); c.rotate(rot, x, y)
        val arc = cur[ARC].coerceIn(0f, 1f); val heart = cur[HEART].coerceIn(0f, 1f)
        val sq = 1f - max(arc, heart)
        if (sq > .02f) {
            val r = min(w, hh) * .3f
            paint.style = Paint.Style.FILL; paint.color = COLOR
            for (i in 3 downTo 1) {
                val g = i * .014f * height
                paint.alpha = (20 * sq).toInt()
                rect.set(x - w / 2 - g, y - hh / 2 - g, x + w / 2 + g, y + hh / 2 + g)
                c.drawRoundRect(rect, r + g, r + g, paint)
            }
            paint.alpha = (255 * sq).toInt()
            rect.set(x - w / 2, y - hh / 2, x + w / 2, y + hh / 2)
            c.drawRoundRect(rect, r, r, paint)
        }
        if (arc > .02f) {                       // عيون ضاحكة ^
            paint.style = Paint.Style.STROKE; paint.color = COLOR
            paint.strokeCap = Paint.Cap.ROUND; paint.strokeWidth = .05f * height * S
            paint.alpha = (255 * arc).toInt()
            rect.set(x - w / 2, y - hh * .35f, x + w / 2, y + hh * .65f)
            c.drawArc(rect, 200f, 140f, false, paint)
        }
        if (heart > .02f) {                     // عيون قلب
            val s = min(w, hh) * 1.05f
            path.reset()
            path.moveTo(x, y + s * .45f)
            path.cubicTo(x - s * .75f, y + s * .05f, x - s * .6f, y - s * .55f, x, y - s * .2f)
            path.cubicTo(x + s * .6f, y - s * .55f, x + s * .75f, y + s * .05f, x, y + s * .45f)
            path.close()
            paint.style = Paint.Style.FILL; paint.color = PINK; paint.alpha = (255 * heart).toInt()
            c.drawPath(path, paint)
        }
        paint.alpha = 255
        c.restore()
    }

    private fun tears(c: Canvas, cx: Float, gap: Float, dx: Float, ey: Float, eh: Float, ew: Float, h: Float) {
        for (side in 0..1) {
            val x = (if (side == 0) cx - gap else cx + gap) + dx + (if (side == 0) -ew * .25f else ew * .25f)
            val frac = (t * .7f + side * .5f) % 1f
            val y = ey + eh / 2 + frac * .2f * h * S
            paint.style = Paint.Style.FILL; paint.color = COLOR
            paint.alpha = (200 * (1 - frac) * cur[TEAR]).toInt().coerceIn(0, 255)
            c.drawCircle(x, y, .02f * h * S, paint)
        }
        paint.alpha = 255
    }

    private fun mouth(c: Canvas, cx: Float, my: Float, h: Float) {
        val half = .115f * h * S * cur[MW]
        val x0 = cx - half; val x1 = cx + half
        val d = cur[SM] * .045f * h * S
        val o = openNow * .13f * h * S
        path.reset()
        path.moveTo(x0, my)
        path.quadTo(cx, my + 2 * d, x1, my)
        path.quadTo(cx, 2 * (my + d + o) - my, x0, my)
        path.close()
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
        paint.color = COLOR
        for (i in 3 downTo 1) {
            paint.strokeWidth = .024f * h * S + i * .02f * h * S
            paint.alpha = 18
            c.drawPath(path, paint)
        }
        if (o > 2f) {
            paint.style = Paint.Style.FILL; paint.color = Color.BLACK
            c.drawPath(path, paint)
        }
        paint.style = Paint.Style.STROKE; paint.color = COLOR
        paint.strokeWidth = .024f * h * S; paint.alpha = 255
        c.drawPath(path, paint)
    }
}
