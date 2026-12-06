package com.sohail.wheel

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View

/** The whole screen: brake pedal (left), gas pedal (right), buttons and live wheel in the middle. */
class WheelView(private val act: MainActivity) : View(act) {

    // Xbox button bits (must match the PC receiver)
    companion object {
        const val A = 1; const val B = 2; const val X = 4; const val Y = 8
        const val LB = 16; const val RB = 32; const val BACK = 64; const val START = 128
        const val LS = 256; const val RS = 512
        const val UP = 1024; const val DOWN = 2048; const val LEFT = 4096; const val RIGHT = 8192

        const val ACT_CENTER = -1
        const val ACT_SETTINGS = -2
        const val GAS = -10
        const val BRAKE = -11
    }

    /** A screen control. Position is in fractions of the screen (0..1). */
    private class Ctl(
        val label: String, val sub: String, val code: Int,
        val l: Float, val t: Float, val r: Float, val b: Float
    ) {
        val rect = RectF()
        var down = false
        var value = 0f      // pedals only
    }

    private val ctls = listOf(
        // pedals
        Ctl("BRAKE", "LT", BRAKE, 0.02f, 0.30f, 0.21f, 0.96f),
        Ctl("GAS", "RT", GAS, 0.79f, 0.30f, 0.98f, 0.96f),
        // above the pedals
        Ctl("◀", "", LEFT, 0.02f, 0.04f, 0.105f, 0.26f),
        Ctl("▶", "", RIGHT, 0.125f, 0.04f, 0.21f, 0.26f),
        Ctl("▲", "", UP, 0.79f, 0.04f, 0.875f, 0.26f),
        Ctl("▼", "", DOWN, 0.895f, 0.04f, 0.98f, 0.26f),
        // top row in the middle
        Ctl("CENTER", "seedha", ACT_CENTER, 0.25f, 0.04f, 0.36f, 0.17f),
        Ctl("MAP", "View", BACK, 0.37f, 0.04f, 0.48f, 0.17f),
        Ctl("MENU", "Start", START, 0.52f, 0.04f, 0.63f, 0.17f),
        Ctl("⚙", "settings", ACT_SETTINGS, 0.64f, 0.04f, 0.75f, 0.17f),
        // driving buttons
        Ctl("GEAR −", "X", X, 0.25f, 0.56f, 0.40f, 0.75f),
        Ctl("REWIND", "Y", Y, 0.25f, 0.77f, 0.40f, 0.96f),
        Ctl("HAND\nBRAKE", "A", A, 0.42f, 0.56f, 0.58f, 0.96f),
        Ctl("GEAR +", "B", B, 0.60f, 0.56f, 0.75f, 0.75f),
        Ctl("LOOK\nBACK", "RS", RS, 0.60f, 0.77f, 0.75f, 0.96f),
    )

    private val owner = HashMap<Int, Ctl>()   // pointerId -> control

    // ---------- paints ----------
    private val cyan = Color.parseColor("#00E5FF")
    private val bgPaint = Paint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88A4B8"); textAlign = Paint.Align.CENTER
    }

    private var ticking = false
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            if (ticking) postDelayed(this, 33)
        }
    }

    fun startTicking() { if (!ticking) { ticking = true; post(tick) } }
    fun stopTicking() { ticking = false; removeCallbacks(tick); releaseAll() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        for (c in ctls) c.rect.set(c.l * w, c.t * h, c.r * w, c.b * h)
        bgPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            Color.parseColor("#1B2638"), Color.parseColor("#070B12"), Shader.TileMode.CLAMP)
        text.textSize = h * 0.045f
        small.textSize = h * 0.032f
    }

    // ---------- touch (multi-finger) ----------

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val id = e.getPointerId(i)
                val x = e.getX(i); val y = e.getY(i)
                val c = hit(x, y)
                if (c != null) {
                    owner[id] = c
                    when (c.code) {
                        ACT_CENTER -> act.recenter()
                        ACT_SETTINGS -> { releaseAll(); act.openSettings(); return true }
                        else -> act.tap()
                    }
                    if (c.code == GAS || c.code == BRAKE) c.value = pedalValue(c, y)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val c = owner[e.getPointerId(i)] ?: continue
                    if (c.code == GAS || c.code == BRAKE) c.value = pedalValue(c, e.getY(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                owner.remove(e.getPointerId(e.actionIndex))
            }
            MotionEvent.ACTION_CANCEL -> owner.clear()
        }
        apply()
        return true
    }

    private fun hit(x: Float, y: Float): Ctl? {
        // a little extra margin makes buttons easier to hit while turning
        val pad = height * 0.015f
        return ctls.firstOrNull {
            x >= it.rect.left - pad && x <= it.rect.right + pad &&
                y >= it.rect.top - pad && y <= it.rect.bottom + pad
        }
    }

    private fun pedalValue(c: Ctl, y: Float): Float {
        if (!act.analogPedals) return 1f
        // finger at the bottom = light press (25%), at the top = full (100%)
        val f = ((c.rect.bottom - y) / c.rect.height()).coerceIn(0f, 1f)
        return 0.25f + 0.75f * f
    }

    private fun apply() {
        var mask = 0
        var gas = 0f
        var brake = 0f
        for (c in ctls) c.down = false
        for (c in owner.values) {
            c.down = true
            when {
                c.code == GAS -> gas = maxOf(gas, c.value)
                c.code == BRAKE -> brake = maxOf(brake, c.value)
                c.code > 0 -> mask = mask or c.code
            }
        }
        act.net.gas = gas
        act.net.brake = brake
        act.net.buttons = mask
    }

    private fun releaseAll() {
        owner.clear()
        apply()
    }

    // ---------- drawing ----------

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        cv.drawRect(0f, 0f, w, h, bgPaint)

        for (c in ctls) drawCtl(cv, c, h)
        drawWheel(cv, w, h)
    }

    private fun drawCtl(cv: Canvas, c: Ctl, h: Float) {
        val r = h * 0.03f
        val isPedal = c.code == GAS || c.code == BRAKE
        fill.shader = null
        fill.color = if (c.down) Color.parseColor("#1E4B5C") else Color.parseColor("#172231")
        cv.drawRoundRect(c.rect, r, r, fill)

        if (isPedal && c.down) {
            // fill level
            val level = RectF(c.rect.left, c.rect.bottom - c.rect.height() * c.value, c.rect.right, c.rect.bottom)
            fill.color = if (c.code == GAS) Color.parseColor("#5500E5FF") else Color.parseColor("#55FF3D5A")
            cv.drawRoundRect(level, r, r, fill)
        }
        if (isPedal) {
            // grip lines like a real pedal
            stroke.strokeWidth = h * 0.006f
            stroke.color = Color.parseColor("#2C3E52")
            val n = 6
            for (k in 1..n) {
                val yy = c.rect.top + c.rect.height() * k / (n + 1)
                cv.drawLine(c.rect.left + c.rect.width() * 0.2f, yy, c.rect.right - c.rect.width() * 0.2f, yy, stroke)
            }
        }

        stroke.strokeWidth = h * 0.005f
        stroke.color = if (c.down) cyan else Color.parseColor("#2F4A60")
        if (isPedal && c.code == BRAKE && c.down) stroke.color = Color.parseColor("#FF3D5A")
        cv.drawRoundRect(c.rect, r, r, stroke)

        // label (can be two lines)
        val lines = c.label.split("\n")
        val lh = text.textSize * 1.1f
        val cy = c.rect.centerY() - (lines.size - 1) * lh / 2f + text.textSize * 0.35f - (if (c.sub.isNotEmpty()) small.textSize * 0.5f else 0f)
        text.color = if (c.down) cyan else Color.WHITE
        for ((k, ln) in lines.withIndex()) cv.drawText(ln, c.rect.centerX(), cy + k * lh, text)
        if (c.sub.isNotEmpty()) {
            val sub = if (isPedal && c.down) "${(c.value * 100).toInt()}%" else c.sub
            cv.drawText(sub, c.rect.centerX(), cy + (lines.size - 1) * lh + small.textSize * 1.4f, small)
        }
    }

    private fun drawWheel(cv: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val cy = h * 0.37f
        val rad = h * 0.14f
        val net = act.net

        // status line
        small.color = if (net.connected) Color.parseColor("#3DFF8A") else Color.parseColor("#FFB13D")
        val status = if (net.connected) "● PC connected  ${net.pcAddr?.hostAddress ?: ""}"
        else "● PC dhoond raha hoon… PC pe receiver chalao"
        cv.drawText(status, cx, h * 0.215f, small)
        small.color = Color.parseColor("#88A4B8")

        // wheel graphic, turned by the current angle
        cv.save()
        cv.rotate(act.steerDeg.coerceIn(-act.range / 2f, act.range / 2f), cx, cy)
        stroke.color = cyan
        stroke.strokeWidth = h * 0.022f
        cv.drawCircle(cx, cy, rad, stroke)
        stroke.strokeWidth = h * 0.016f
        cv.drawLine(cx - rad, cy, cx - rad * 0.25f, cy, stroke)
        cv.drawLine(cx + rad, cy, cx + rad * 0.25f, cy, stroke)
        cv.drawLine(cx, cy + rad, cx, cy + rad * 0.25f, stroke)
        fill.color = cyan
        cv.drawCircle(cx, cy, rad * 0.25f, fill)
        fill.color = Color.parseColor("#FF3D5A")
        cv.drawRect(cx - h * 0.008f, cy - rad - h * 0.018f, cx + h * 0.008f, cy - rad + h * 0.018f, fill)
        cv.restore()

        // steering bar
        val barL = w * 0.30f; val barR = w * 0.70f; val barY = h * 0.535f
        stroke.color = Color.parseColor("#2F4A60"); stroke.strokeWidth = h * 0.012f
        cv.drawLine(barL, barY, barR, barY, stroke)
        val sx = cx + (barR - barL) / 2f * net.steer
        stroke.color = cyan
        cv.drawLine(cx, barY, sx, barY, stroke)
        text.color = Color.WHITE
        cv.drawText("${act.steerDeg.toInt()}°", w * 0.68f, cy, text)
        cv.drawText("±${act.range / 2}°", w * 0.68f, cy + small.textSize * 1.3f, small)
    }
}
