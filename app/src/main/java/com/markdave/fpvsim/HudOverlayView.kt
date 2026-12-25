package com.markdave.fpvsim

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.tan

/** Touch-stick fallback values (used when no USB packets are arriving). */
object TouchInput {
    @Volatile var throttle = 0f
    @Volatile var pitchDeg = 0f
    @Volatile var rollDeg = 0f
    @Volatile var joyX = 0f
    @Volatile var joyY = 0f
}

/** Translucent FPV OSD drawn over the GL view: telemetry, framing guides, proximity, flashes, touch sticks. */
class HudOverlayView(context: Context) : View(context) {
    var showFraming = true
    var touchEnabled = true
    var vrMode = false
    var recording = false
    var recordStartMs = 0L
    var coopText = ""
    var droneText = ""          // e.g. "AVATA 360 · 360° · 0:42 saved"
    var creditText = ""         // map credit on real-place levels
    var reframeText = ""        // shown with a progress bar while reframing
    var reframeProgress = -1f   // 0..1, or -1 when not reframing

    private var flashColor = Color.GREEN
    private var flashUntil = 0L
    private var lastMessage = ""
    private var messageUntil = 0L

    private val dp = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.hudText; textSize = 13 * dp; typeface = Typeface.MONOSPACE
        setShadowLayer(3 * dp, 0f, 0f, Palette.hudShadow)
    }
    private val big = Paint(text).apply { textSize = 22 * dp; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255); strokeWidth = 1.5f * dp; style = Paint.Style.STROKE }
    private val guide = Paint(line).apply { color = Color.argb(70, 255, 255, 255); strokeWidth = 1 * dp }
    private val panel = Paint().apply { color = Palette.hudPanel }
    private val flash = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 14 * dp }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    private class Stick { var cx = 0f; var cy = 0f; var r = 0f; var dx = 0f; var dy = 0f; var pointer = -1 }
    private val left = Stick()
    private val right = Stick()
    private var thrX = 0f; private var thrTop = 0f; private var thrBottom = 0f; private var thrPointer = -1

    fun flash(green: Boolean) {
        flashColor = if (green) Color.rgb(60, 255, 120) else Color.rgb(255, 60, 60)
        flashUntil = System.currentTimeMillis() + 450
    }

    fun message(m: String) { lastMessage = m; messageUntil = System.currentTimeMillis() + 2200 }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val r = min(w, h) * 0.14f
        left.r = r; left.cx = r * 1.5f; left.cy = h - r * 1.45f
        right.r = r; right.cx = w - r * 1.5f; right.cy = h - r * 1.45f
        thrX = w - r * 3.5f; thrTop = h - r * 2.8f; thrBottom = h - r * 0.3f
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!touchEnabled || vrMode) return false
        val idx = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val x = e.getX(idx); val y = e.getY(idx); val id = e.getPointerId(idx)
                when {
                    hypot(x - left.cx, y - left.cy) < left.r * 1.6f && left.pointer < 0 -> left.pointer = id
                    hypot(x - right.cx, y - right.cy) < right.r * 1.6f && right.pointer < 0 -> right.pointer = id
                    x > thrX - left.r * 0.6f && x < thrX + left.r * 0.6f && y > thrTop - 20 * dp && thrPointer < 0 -> thrPointer = id
                    else -> return e.actionMasked != MotionEvent.ACTION_DOWN
                }
                updatePointers(e)
            }
            MotionEvent.ACTION_MOVE -> updatePointers(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val id = e.getPointerId(idx)
                val all = e.actionMasked == MotionEvent.ACTION_CANCEL
                if (all || id == left.pointer) { left.pointer = -1; left.dx = 0f; left.dy = 0f }
                if (all || id == right.pointer) { right.pointer = -1; right.dx = 0f; right.dy = 0f }
                if (all || id == thrPointer) thrPointer = -1   // throttle stays where you left it
                publish()
            }
        }
        return true
    }

    private fun updatePointers(e: MotionEvent) {
        for (i in 0 until e.pointerCount) {
            val id = e.getPointerId(i); val x = e.getX(i); val y = e.getY(i)
            for (s in arrayOf(left, right)) if (s.pointer == id) {
                var dx = (x - s.cx) / s.r; var dy = (y - s.cy) / s.r
                val len = hypot(dx, dy)
                if (len > 1f) { dx /= len; dy /= len }
                s.dx = dx; s.dy = dy
            }
            if (id == thrPointer) TouchInput.throttle = ((thrBottom - y) / (thrBottom - thrTop)).coerceIn(0f, 1f)
        }
        publish()
    }

    private fun publish() {
        TouchInput.joyX = left.dx
        TouchInput.joyY = -left.dy
        TouchInput.rollDeg = right.dx * 45f
        TouchInput.pitchDeg = -right.dy * 40f
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat(); val h = height.toFloat()
        val now = System.currentTimeMillis()

        if (now < flashUntil) {
            val a = ((flashUntil - now) / 450f * 220).toInt()
            flash.color = Color.argb(a, Color.red(flashColor), Color.green(flashColor), Color.blue(flashColor))
            c.drawRect(0f, 0f, w, h, flash)
        }
        if (vrMode) {
            c.drawText("VR  ${"%.0f".format(Telemetry.speedKmh)} km/h  Gaps ${Telemetry.gapsCleared}", w / 2 - 110 * dp, h - 12 * dp, text)
            postInvalidateDelayed(50); return
        }

        val cx = w / 2; val cy = h / 2
        if (showFraming) {
            for (i in 1..2) {
                c.drawLine(w * i / 3, 0f, w * i / 3, h, guide)
                c.drawLine(0f, h * i / 3, w, h * i / 3, guide)
            }
            // Horizon level line: moves with pitch, rotates against roll
            val focal = (h / 2) / tan(Math.toRadians(37.5)).toFloat()
            val off = tan(Math.toRadians(Telemetry.pitchDeg.toDouble())).toFloat() * focal
            c.save()
            c.rotate(-Telemetry.rollDeg, cx, cy)
            c.drawLine(cx - w * 0.22f, cy + off, cx - w * 0.06f, cy + off, line)
            c.drawLine(cx + w * 0.06f, cy + off, cx + w * 0.22f, cy + off, line)
            c.restore()
            // Point-to-fly reticle
            c.drawCircle(cx, cy, 14 * dp, line)
            c.drawLine(cx - 24 * dp, cy, cx - 16 * dp, cy, line); c.drawLine(cx + 16 * dp, cy, cx + 24 * dp, cy, line)
            c.drawLine(cx, cy - 24 * dp, cx, cy - 16 * dp, line)
            c.drawCircle(cx, cy, 2 * dp, line)
        }

        // Telemetry block (left)
        val tx = 12 * dp; var ty = h * 0.30f
        val rows = arrayListOf(
            "THR %3.0f %%".format(Telemetry.throttlePct),
            "SPD %5.1f km/h".format(Telemetry.speedKmh),
            "ALT %5.1f m".format(Telemetry.altitudeM),
            "PIT %+5.0f°".format(Telemetry.pitchDeg),
            "ROL %+5.0f°".format(Telemetry.rollDeg),
            "FPS %3d".format(Telemetry.fps),
        )
        if (Telemetry.targetM < 90f) rows.add("CAR %5.1f m".format(Telemetry.targetM))   // chase distance
        c.drawRect(tx - 6 * dp, ty - 16 * dp, tx + 150 * dp, ty + rows.size * 18 * dp - 8 * dp, panel)
        for (r in rows) { c.drawText(r, tx, ty, text); ty += 18 * dp }
        if (Fx.showPerf) {      // performance overlay (Settings): two lines along the bottom
            val lines = FramePerf.text.split('\n')
            val py = h - 64 * dp
            c.drawRect(tx - 6 * dp, py - 16 * dp, w * 0.62f, py + lines.size * 18 * dp - 8 * dp, panel)
            lines.forEachIndexed { i, l -> c.drawText(l, tx, py + i * 18 * dp, text) }
        }

        // Gaps / streak (top right, under the control bar)
        val gx = w - 175 * dp; val gy = 70 * dp
        c.drawRect(gx - 8 * dp, gy - 26 * dp, w - 8 * dp, gy + 26 * dp, panel)
        c.drawText("GAPS ${Telemetry.gapsCleared}", gx, gy, big)
        c.drawText("STREAK ${Telemetry.streak}  BEST ${Telemetry.bestStreak}", gx, gy + 20 * dp, text)

        // Prop-guard proximity warning (< 0.5 m)
        val prox = Telemetry.proximityM
        if (prox < 0.5f) {
            fill.color = Color.argb(200, 255, if (prox < 0.2f) 40 else 160, 40)
            val msg = "PROXIMITY %.2f m".format(prox)
            val tw = big.measureText(msg)
            c.drawRect(cx - tw / 2 - 10 * dp, cy + 50 * dp, cx + tw / 2 + 10 * dp, cy + 84 * dp, fill)
            c.drawText(msg, cx - tw / 2, cy + 76 * dp, big)
        }

        if (recording) {
            val secs = (now - recordStartMs) / 1000
            fill.color = if ((now / 500) % 2 == 0L) Color.RED else Color.argb(120, 255, 0, 0)
            c.drawCircle(cx - 40 * dp, 70 * dp, 7 * dp, fill)
            c.drawText("REC %02d:%02d".format(secs / 60, secs % 60), cx - 28 * dp, 75 * dp, text)
        }
        if (coopText.isNotEmpty()) c.drawText(coopText, tx, h * 0.30f - 26 * dp, text)
        if (droneText.isNotEmpty()) c.drawText(droneText, tx, h * 0.30f - (if (coopText.isNotEmpty()) 44 else 26) * dp, text)
        if (creditText.isNotEmpty()) c.drawText(creditText, 10 * dp, h - 8 * dp, text)
        val orbit = Telemetry.orbitText
        if (orbit.isNotEmpty()) c.drawText(orbit, tx, h * 0.30f - (if (coopText.isNotEmpty()) 62 else 44) * dp, text)
        if (reframeProgress >= 0f) {
            // Reframe: progress bar along the bottom with the time and the hint
            val bx0 = w * 0.2f; val bx1 = w * 0.8f; val by = h - 30 * dp
            c.drawRect(bx0 - 10 * dp, by - 30 * dp, bx1 + 10 * dp, by + 12 * dp, panel)
            c.drawLine(bx0, by, bx1, by, guide)
            fill.color = Palette.accent
            c.drawRect(bx0, by - 2 * dp, bx0 + (bx1 - bx0) * reframeProgress.coerceIn(0f, 1f), by + 2 * dp, fill)
            c.drawText(reframeText, bx0, by - 10 * dp, text)
        }
        if (now < messageUntil) {
            val tw = text.measureText(lastMessage)
            c.drawText(lastMessage, cx - tw / 2, cy - 50 * dp, text)
        }

        if (touchEnabled) drawSticks(c)
        postInvalidateDelayed(33)
    }

    private fun drawSticks(c: Canvas) {
        for ((s, label) in listOf(left to "ALT / SLIDE", right to "AIM / BANK")) {
            fill.color = Color.argb(50, 255, 255, 255)
            c.drawCircle(s.cx, s.cy, s.r, fill)
            c.drawCircle(s.cx, s.cy, s.r, line)
            fill.color = Color.argb(150, 255, 255, 255)
            c.drawCircle(s.cx + s.dx * s.r, s.cy + s.dy * s.r, s.r * 0.35f, fill)
            val tw = text.measureText(label)
            c.drawText(label, s.cx - tw / 2, s.cy - s.r - 8 * dp, text)
        }
        val bw = left.r * 0.35f
        fill.color = Color.argb(50, 255, 255, 255)
        c.drawRect(thrX - bw, thrTop, thrX + bw, thrBottom, fill)
        val ty = thrBottom - TouchInput.throttle * (thrBottom - thrTop)
        fill.color = Color.argb(170, 255, 190, 40)
        c.drawRect(thrX - bw, ty, thrX + bw, thrBottom, fill)
        val tw = text.measureText("THR")
        c.drawText("THR", thrX - tw / 2, thrTop - 8 * dp, text)
    }
}
