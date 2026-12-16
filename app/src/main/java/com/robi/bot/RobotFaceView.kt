package com.robi.bot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

enum class Emotion { NEUTRAL, HAPPY, SAD, ANGRY, SURPRISED, LOVE, SLEEPY, THINKING, LISTENING }

/** Wajah robot futuristik: mata neon animasi, kedip, tatapan mengikuti target, ekspresi. */
class RobotFaceView(ctx: Context) : View(ctx) {

    var emotion: Emotion = Emotion.NEUTRAL
    var talking = false
    var hud = ""

    private var caption = ""
    private var captionUntil = 0L

    private var tx = 0f
    private var ty = 0f
    private var cx = 0f
    private var cy = 0f
    private var lastLookSet = 0L
    private var wanderAt = 0L

    private var blinkStart = 0L
    private var nextBlink = 0L
    private var openness = 1f
    private var lastFrame = 0L

    private val bg = 0xFF03060D.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val path = Path()
    private val rect = RectF()

    fun look(x: Float, y: Float) {
        tx = x.coerceIn(-1f, 1f)
        ty = y.coerceIn(-1f, 1f)
        lastLookSet = SystemClock.uptimeMillis()
    }

    fun showCaption(text: String, ms: Long = 6000) {
        caption = text
        captionUntil = SystemClock.uptimeMillis() + ms
    }

    private val ticker = object : Runnable {
        override fun run() {
            update()
            invalidate()
            postOnAnimation(this)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrame = SystemClock.uptimeMillis()
        postOnAnimation(ticker)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    private fun update() {
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastFrame).coerceIn(1, 100)
        lastFrame = now

        // tatapan bebas jika tidak ada target dalam 3 detik
        if (now - lastLookSet > 3000 && now > wanderAt) {
            tx = Random.nextFloat() * 1.4f - 0.7f
            ty = (Random.nextFloat() - 0.5f) * 0.6f
            wanderAt = now + 1500 + Random.nextLong(2500)
        }
        val k = 1f - exp(-dt / 110.0).toFloat()
        cx += (tx - cx) * k
        cy += (ty - cy) * k

        // kedip
        if (blinkStart == 0L && now > nextBlink) blinkStart = now
        if (blinkStart != 0L) {
            val t = (now - blinkStart) / 190f
            if (t >= 1f) {
                blinkStart = 0L
                openness = 1f
                nextBlink = now + 2500 + Random.nextLong(3500)
            } else {
                openness = abs(2f * t - 1f)
            }
        }
        if (caption.isNotEmpty() && now > captionUntil) caption = ""
    }

    private fun colorFor(e: Emotion) = when (e) {
        Emotion.NEUTRAL -> 0xFF00E5FF.toInt()
        Emotion.HAPPY -> 0xFF18FFFF.toInt()
        Emotion.SAD -> 0xFF448AFF.toInt()
        Emotion.ANGRY -> 0xFFFF1744.toInt()
        Emotion.SURPRISED -> 0xFFE0F7FA.toInt()
        Emotion.LOVE -> 0xFFFF4081.toInt()
        Emotion.SLEEPY -> 0xFF5C7C99.toInt()
        Emotion.THINKING -> 0xFFFFD740.toInt()
        Emotion.LISTENING -> 0xFF69F0AE.toInt()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val now = SystemClock.uptimeMillis()
        canvas.drawColor(bg)
        val col = colorFor(emotion)

        var ew = w * 0.17f
        var eh = h * 0.46f
        if (emotion == Emotion.SURPRISED) { ew *= 1.15f; eh *= 1.15f }
        val open = (if (emotion == Emotion.SLEEPY) openness * 0.45f else openness).coerceAtLeast(0.07f)
        val ecyBase = h * 0.45f + cy * h * 0.05f

        for (side in 0..1) {
            val isLeft = side == 0
            val ecx = (if (isLeft) w * 0.29f else w * 0.71f) + cx * w * 0.045f
            var curW = ew
            var curH = eh * open
            var ecy = ecyBase
            if (emotion == Emotion.THINKING) {
                ecy -= h * 0.04f
                if (!isLeft) { curW *= 0.8f; curH *= 0.8f }
            }
            drawEye(canvas, ecx, ecy, curW, curH, isLeft, col, now)
        }

        drawMouth(canvas, w, h, col, now)
        drawFrame(canvas, w, h, col)
        drawHud(canvas, h, col)
        drawCaption(canvas, w, h)
    }

    private fun drawEye(c: Canvas, x: Float, y: Float, ew: Float, eh: Float, isLeft: Boolean, col: Int, now: Long) {
        when (emotion) {
            Emotion.HAPPY -> {
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                rect.set(x - ew / 2, y - eh * 0.1f, x + ew / 2, y + eh * 0.5f)
                for (i in 4 downTo 1) {
                    paint.color = col
                    paint.alpha = 22
                    paint.strokeWidth = ew * 0.26f + i * ew * 0.08f
                    c.drawArc(rect, 200f, 140f, false, paint)
                }
                paint.color = col
                paint.alpha = 255
                paint.strokeWidth = ew * 0.26f
                c.drawArc(rect, 200f, 140f, false, paint)
                paint.style = Paint.Style.FILL
            }
            Emotion.LOVE -> {
                val pulse = 1f + 0.08f * sin(now / 140.0).toFloat()
                for (i in 3 downTo 1) {
                    heart(x, y, ew * 0.5f * pulse * (1f + i * 0.10f))
                    paint.style = Paint.Style.FILL
                    paint.color = col
                    paint.alpha = 26
                    c.drawPath(path, paint)
                }
                heart(x, y, ew * 0.5f * pulse)
                paint.color = col
                paint.alpha = 255
                c.drawPath(path, paint)
            }
            else -> {
                val l = x - ew / 2
                val r = x + ew / 2
                val t = y - eh / 2
                val clipLid = emotion == Emotion.ANGRY || emotion == Emotion.SAD
                if (clipLid) {
                    val drop = eh * 0.42f
                    val outerX = if (isLeft) l else r
                    val innerX = if (isLeft) r else l
                    val yOuter = if (emotion == Emotion.ANGRY) t else t + drop
                    val yInner = if (emotion == Emotion.ANGRY) t + drop else t - 2f
                    val slope = (yInner - yOuter) / (innerX - outerX)
                    val pad = ew * 0.6f
                    fun yAt(px: Float) = yOuter + slope * (px - outerX)
                    path.reset()
                    path.moveTo(l - pad, yAt(l - pad))
                    path.lineTo(r + pad, yAt(r + pad))
                    path.lineTo(r + pad, height.toFloat())
                    path.lineTo(l - pad, height.toFloat())
                    path.close()
                    c.save()
                    c.clipPath(path)
                }
                val radius = min(ew, eh) * 0.36f
                paint.style = Paint.Style.FILL
                for (i in 4 downTo 1) {
                    val g = i * ew * 0.045f
                    rect.set(l - g, t - g, r + g, y + eh / 2 + g)
                    paint.color = col
                    paint.alpha = 20
                    c.drawRoundRect(rect, radius + g, radius + g, paint)
                }
                rect.set(l, t, r, y + eh / 2)
                paint.color = col
                paint.alpha = 255
                c.drawRoundRect(rect, radius, radius, paint)
                // kilau
                paint.color = 0xFFFFFFFF.toInt()
                paint.alpha = 90
                rect.set(l + ew * 0.14f, t + eh * 0.08f, l + ew * 0.46f, t + eh * 0.2f)
                c.drawRoundRect(rect, 12f, 12f, paint)
                paint.alpha = 255
                if (clipLid) c.restore()
            }
        }
    }

    private fun heart(x: Float, y: Float, s: Float) {
        path.reset()
        path.moveTo(x, y + s * 0.9f)
        path.cubicTo(x - s * 1.4f, y - s * 0.1f, x - s * 0.7f, y - s * 1.1f, x, y - s * 0.35f)
        path.cubicTo(x + s * 0.7f, y - s * 1.1f, x + s * 1.4f, y - s * 0.1f, x, y + s * 0.9f)
        path.close()
    }

    private fun drawMouth(c: Canvas, w: Float, h: Float, col: Int, now: Long) {
        val mx = w / 2
        val my = h * 0.84f
        paint.color = col
        paint.alpha = 210
        if (talking) {
            paint.style = Paint.Style.FILL
            val mh = h * 0.012f + h * 0.03f * abs(sin(now / 90.0).toFloat())
            rect.set(mx - w * 0.035f, my - mh, mx + w * 0.035f, my + mh)
            c.drawRoundRect(rect, mh, mh, paint)
        } else if (emotion == Emotion.HAPPY || emotion == Emotion.LOVE) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = h * 0.012f
            rect.set(mx - w * 0.04f, my - h * 0.03f, mx + w * 0.04f, my + h * 0.03f)
            c.drawArc(rect, 20f, 140f, false, paint)
        } else if (emotion == Emotion.SAD) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = h * 0.012f
            rect.set(mx - w * 0.035f, my - h * 0.01f, mx + w * 0.035f, my + h * 0.05f)
            c.drawArc(rect, 200f, 140f, false, paint)
        }
        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    private fun drawFrame(c: Canvas, w: Float, h: Float, col: Int) {
        paint.style = Paint.Style.STROKE
        paint.color = col
        paint.alpha = 90
        paint.strokeWidth = 3f
        val m = h * 0.04f
        val l = h * 0.07f
        c.drawLine(m, m, m + l, m, paint); c.drawLine(m, m, m, m + l, paint)
        c.drawLine(w - m, m, w - m - l, m, paint); c.drawLine(w - m, m, w - m, m + l, paint)
        c.drawLine(m, h - m, m + l, h - m, paint); c.drawLine(m, h - m, m, h - m - l, paint)
        c.drawLine(w - m, h - m, w - m - l, h - m, paint); c.drawLine(w - m, h - m, w - m, h - m - l, paint)
        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    private fun drawHud(c: Canvas, h: Float, col: Int) {
        if (hud.isEmpty()) return
        hudPaint.color = col
        hudPaint.alpha = 150
        hudPaint.textSize = h * 0.03f
        var y = h * 0.04f + h * 0.07f + hudPaint.textSize
        val x = h * 0.04f + h * 0.02f
        for (line in hud.split("\n")) {
            c.drawText(line, x, y, hudPaint)
            y += hudPaint.textSize * 1.35f
        }
    }

    private fun drawCaption(c: Canvas, w: Float, h: Float) {
        if (caption.isEmpty()) return
        textPaint.color = 0xFFE6F7FF.toInt()
        textPaint.alpha = 190
        textPaint.textSize = h * 0.045f
        val tw = (w * 0.8f).toInt()
        val layout = StaticLayout.Builder.obtain(caption, 0, caption.length, textPaint, tw)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        c.save()
        c.translate((w - tw) / 2f, h * 0.88f)
        layout.draw(c)
        c.restore()
    }
}
