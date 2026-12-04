package com.wristeyes

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The WristEyes character: two big glossy blue eyes on black that blink, look around and react.
 * Everything is drawn on a Canvas and eased toward targets every frame,
 * so state changes always animate smoothly.
 */
class EyesView(context: Context) : View(context) {

    enum class Mood { IDLE, LISTENING, THINKING, SPEAKING, HAPPY, CONFUSED, SLEEPY }

    var mood: Mood = Mood.IDLE
        set(value) {
            if (field != value) moodSince = SystemClock.uptimeMillis()
            field = value
        }

    private var moodSince = SystemClock.uptimeMillis()

    // Eased values (current) and where they are heading (target).
    private var lookX = 0f; private var lookY = 0f
    private var targetLookX = 0f; private var targetLookY = 0f
    private var openness = 1f          // 1 = open, 0 = closed (blink)
    private var ears = 0f              // 0 = hidden, 1 = fully out
    private var mouth = 0f             // 0 = smile line, 1 = wide open
    private var happy = 0f             // 1 = ^ ^ eyes
    private var squint = 0f            // confused: one eye smaller
    private var pupilScale = 1f

    private var nextBlink = 0L
    private var blinkStart = -1L
    private var nextWander = 0L

    // Shared palette of WristEyes, DropBuddy and Air Move: amber and sage on black.
    private val pale = Color.rgb(238, 235, 221)
    private val accent = Color.rgb(232, 165, 75)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val sclera = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lidShade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iris = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderMatrix = Matrix()
    private val rect = RectF()
    private val path = Path()
    private val lidPath = Path()

    // Eye geometry, set in onSizeChanged.
    private var s = 1f
    private var eyeW = 1f
    private var eyeH = 1f
    private var eyeDx = 1f
    private var eyeCy = 1f
    private var irisR = 1f

    init {
        setBackgroundColor(Color.BLACK)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        s = min(w, h).toFloat()
        eyeW = s * 0.33f
        eyeH = s * 0.38f
        eyeDx = s * 0.168f
        eyeCy = h * 0.46f
        irisR = eyeW * 0.39f
        // Shaders are built around (0,0) and moved with a matrix every frame.
        sclera.shader = RadialGradient(-eyeW * 0.12f, -eyeH * 0.18f, eyeH * 0.62f,
            intArrayOf(Color.WHITE, Color.rgb(242, 239, 230), Color.rgb(204, 199, 182)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        lidShade.shader = LinearGradient(0f, -eyeH / 2, 0f, -eyeH * 0.1f,
            Color.argb(90, 12, 12, 8), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        iris.shader = RadialGradient(0f, irisR * 0.1f, irisR,
            // Amber around the pupil fading into sage, like the author's own eyes.
            intArrayOf(Color.rgb(246, 196, 112), Color.rgb(222, 152, 62),
                Color.rgb(146, 156, 112), Color.rgb(52, 58, 40)),
            floatArrayOf(0f, 0.45f, 0.82f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        update(now)

        val cx = width / 2f
        val cy = eyeCy

        // Listening: a soft amber ring pulses around the eyes.
        if (ears > 0.05f) {
            val t = ((now - moodSince) % 1400) / 1400f
            stroke.color = accent
            stroke.alpha = ((1 - t) * 140 * ears).toInt()
            stroke.strokeWidth = s * 0.012f
            canvas.drawCircle(width / 2f, height / 2f, s * (0.40f + 0.08f * t), stroke)
            stroke.alpha = 255
        }

        drawEye(canvas, cx - eyeDx, cy, left = true)
        drawEye(canvas, cx + eyeDx, cy, left = false)

        val below = cy + eyeH / 2 + s * 0.07f
        drawMouth(canvas, cx, below, s, now)
        if (mood == Mood.THINKING) drawDots(canvas, cx, below, s, now)
        if (mood == Mood.CONFUSED) {
            fill.color = accent
            fill.textSize = s * 0.12f
            fill.textAlign = Paint.Align.CENTER
            canvas.drawText("?", cx + s * 0.36f, cy - eyeH * 0.45f, fill)
        }

        postInvalidateOnAnimation()
    }

    /** One glossy cartoon eye centered at (ex, cy). */
    private fun drawEye(c: Canvas, ex: Float, cy: Float, left: Boolean) {
        var open = openness
        if (mood == Mood.SLEEPY) open = min(open, 0.4f)
        if (mood == Mood.CONFUSED && left) open *= (1 - 0.4f * squint)

        if (happy > 0.5f) {
            // Smiling ^ ^ eyes.
            stroke.color = pale
            stroke.strokeWidth = eyeW * 0.13f
            path.reset()
            path.moveTo(ex - eyeW * 0.34f, cy + eyeH * 0.08f)
            path.quadTo(ex, cy - eyeH * 0.38f, ex + eyeW * 0.34f, cy + eyeH * 0.08f)
            c.drawPath(path, stroke)
            return
        }

        // Fully (or almost) closed: a soft curved lid line with lashes.
        if (open < 0.18f) {
            drawClosed(c, ex, cy)
            return
        }

        val top = cy - eyeH / 2
        val bottom = cy + eyeH / 2
        rect.set(ex - eyeW / 2, top, ex + eyeW / 2, bottom)

        // Visible part of the eye: the oval minus whatever the upper lid covers.
        val lidY = top + eyeH * (1 - open)
        val sag = eyeH * 0.07f
        path.reset()
        path.addOval(rect, Path.Direction.CW)
        if (open < 0.98f) {
            lidPath.reset()
            lidPath.moveTo(ex - eyeW, lidY - sag)
            lidPath.quadTo(ex, lidY + sag, ex + eyeW, lidY - sag)
            lidPath.lineTo(ex + eyeW, bottom + eyeH)
            lidPath.lineTo(ex - eyeW, bottom + eyeH)
            lidPath.close()
            path.op(lidPath, Path.Op.INTERSECT)
        }
        shaderMatrix.setTranslate(ex, cy)
        sclera.shader.setLocalMatrix(shaderMatrix)
        c.drawPath(path, sclera)

        c.save()
        c.clipPath(path)

        val px = ex + lookX * eyeW * 0.2f
        val py = cy + eyeH * 0.04f + lookY * eyeH * 0.16f
        val ir = irisR
        shaderMatrix.setTranslate(px, py)
        iris.shader.setLocalMatrix(shaderMatrix)
        c.drawCircle(px, py, ir, iris)

        fill.color = Color.rgb(10, 10, 8)
        c.drawCircle(px, py, ir * 0.44f * pupilScale, fill)

        // Shine.
        fill.color = Color.WHITE
        c.drawCircle(px - ir * 0.30f, py - ir * 0.36f, ir * 0.22f, fill)
        fill.alpha = 150
        c.drawCircle(px + ir * 0.30f, py + ir * 0.30f, ir * 0.08f, fill)
        fill.alpha = 255

        // Soft shadow under the upper lid.
        shaderMatrix.setTranslate(ex, lidY + eyeH / 2)
        lidShade.shader.setLocalMatrix(shaderMatrix)
        c.drawRect(rect, lidShade)
        c.restore()

        // Edge of the upper lid.
        if (open < 0.98f) {
            c.save()
            path.reset()
            path.addOval(rect, Path.Direction.CW)
            c.clipPath(path)
            stroke.color = pale
            stroke.strokeWidth = eyeW * 0.05f
            path.reset()
            path.moveTo(ex - eyeW, lidY - sag)
            path.quadTo(ex, lidY + sag, ex + eyeW, lidY - sag)
            c.drawPath(path, stroke)
            c.restore()
        }
    }

    /** Closed eye: a downward curve with three little lashes. */
    private fun drawClosed(c: Canvas, ex: Float, cy: Float) {
        val y = cy + eyeH * 0.12f
        val hw = eyeW * 0.40f
        val dip = eyeH * 0.16f
        stroke.color = pale
        stroke.strokeWidth = eyeW * 0.09f
        path.reset()
        path.moveTo(ex - hw, y)
        path.quadTo(ex, y + dip * 2, ex + hw, y)
        c.drawPath(path, stroke)
        stroke.strokeWidth = eyeW * 0.06f
        for (i in -1..1) {
            val t = 0.5f + i * 0.3f                       // position along the curve
            val lx = ex - hw + 2 * hw * t
            val ly = y + dip * 2 * 2 * t * (1 - t)        // point on the quad curve
            val dirX = i * 0.5f
            c.drawLine(lx, ly, lx + dirX * eyeW * 0.12f, ly + eyeW * 0.14f, stroke)
        }
    }

    private fun drawMouth(c: Canvas, cx: Float, my: Float, s: Float, now: Long) {
        // No mouth at rest (just the eyes); a small one appears while speaking.
        if (mouth <= 0.05f || mood == Mood.THINKING) return
        val mw = s * 0.08f
        val mh = s * 0.014f + s * 0.06f * mouth
        fill.color = pale
        rect.set(cx - mw / 2, my - mh / 2, cx + mw / 2, my + mh / 2)
        c.drawRoundRect(rect, mw / 2, mh / 2, fill)
    }

    private fun drawDots(c: Canvas, cx: Float, my: Float, s: Float, now: Long) {
        val t = (now - moodSince) / 220
        fill.color = accent
        for (i in 0..2) {
            val active = (t % 3).toInt() == i
            fill.alpha = if (active) 255 else 90
            c.drawCircle(cx + (i - 1) * s * 0.05f, my, s * (if (active) 0.016f else 0.012f), fill)
        }
        fill.alpha = 255
    }

    private fun update(now: Long) {
        // Where to look.
        when (mood) {
            Mood.LISTENING -> { targetLookX = 0f; targetLookY = 0.1f }
            Mood.THINKING -> { targetLookX = 0.7f; targetLookY = -0.8f }
            Mood.SLEEPY -> { targetLookX = 0f; targetLookY = 0.6f }
            else -> if (now > nextWander) {
                targetLookX = Random.nextFloat() * 1.6f - 0.8f
                targetLookY = Random.nextFloat() * 1.0f - 0.5f
                if (Random.nextInt(3) == 0) { targetLookX = 0f; targetLookY = 0f }
                nextWander = now + 1200 + Random.nextLong(2200)
            }
        }
        lookX += (targetLookX - lookX) * 0.12f
        lookY += (targetLookY - lookY) * 0.12f

        // Blink every few seconds (not while happy or sleepy).
        if (nextBlink == 0L) nextBlink = now + 2500
        if (blinkStart < 0 && now > nextBlink && mood != Mood.SLEEPY) blinkStart = now
        openness = if (blinkStart >= 0) {
            val p = (now - blinkStart) / 160f
            if (p >= 1f) {
                blinkStart = -1
                nextBlink = now + 2200 + Random.nextLong(3000)
                1f
            } else abs(1 - 2 * p).coerceIn(0.05f, 1f)
        } else 1f

        ears += ((if (mood == Mood.LISTENING) 1f else 0f) - ears) * 0.15f
        happy += ((if (mood == Mood.HAPPY) 1f else 0f) - happy) * 0.2f
        squint += ((if (mood == Mood.CONFUSED) 1f else 0f) - squint) * 0.15f
        pupilScale += ((if (mood == Mood.LISTENING) 1.15f else 1f) - pupilScale) * 0.15f
        val talk = if (mood == Mood.SPEAKING) (0.5f + 0.5f * sin((now - moodSince) / 85.0).toFloat()) * (0.6f + 0.4f * sin((now - moodSince) / 230.0).toFloat()) else 0f
        mouth += (talk - mouth) * 0.35f
    }
}
