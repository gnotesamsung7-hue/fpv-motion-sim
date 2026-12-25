package com.markdave.fpvsim

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/** FX pack switch (Full / Lite / Off) and sound level, saved in preferences. */
object Fx {
    const val OFF = 0
    const val LITE = 1
    const val FULL = 2
    @Volatile var level = FULL
    @Volatile var volume = 0.7f
    @Volatile var muted = false
    @Volatile var motionBlur = 1      // 0 off, 1 normal (film shutter), 2 strong
    @Volatile var showPerf = false    // performance overlay (frame times) on the OSD
    val shutter get() = if (motionBlur >= 2) 1.0f else 0.5f

    /** Phone set to "remove animations" -> start in Lite (no flicker, no auto-rotate). */
    fun reduceMotion(ctx: Context) =
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        level = p.getInt("fx", if (reduceMotion(ctx)) LITE else FULL)
        volume = p.getFloat("volume", 0.7f)
        muted = p.getBoolean("muted", false)
        motionBlur = p.getInt("motionBlur", if (reduceMotion(ctx)) 0 else 1)
        showPerf = p.getBoolean("showPerf", false)
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putInt("fx", level).putFloat("volume", volume).putBoolean("muted", muted).putInt("motionBlur", motionBlur).putBoolean("showPerf", showPerf).apply()
    }
}

/** Light and dark colors for menus, HUD and settings. The 3D worlds keep their own look. */
object Palette {
    @Volatile var dark = true

    /** Theme choice: "system" (follow the phone), "light" or "dark". */
    fun load(ctx: Context) {
        val choice = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("theme", "system")
        dark = when (choice) {
            "light" -> false
            "dark" -> true
            else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
    }

    val bgRgb get() = if (dark) 0x080C14 else 0xEEF3F7
    val bg get() = Color.rgb(bgRgb shr 16 and 255, bgRgb shr 8 and 255, bgRgb and 255)
    val menuPanel get() = if (dark) Color.argb(200, 8, 12, 20) else Color.argb(215, 255, 255, 255)
    val button get() = if (dark) Color.argb(160, 20, 28, 40) else Color.argb(240, 255, 255, 255)
    val buttonStroke get() = if (dark) Color.argb(90, 255, 255, 255) else Color.argb(110, 20, 40, 60)
    val text get() = if (dark) Color.WHITE else Color.rgb(20, 32, 46)
    val subText get() = if (dark) Color.rgb(190, 198, 208) else Color.rgb(64, 78, 94)
    val accent get() = if (dark) Color.rgb(56, 217, 245) else Color.rgb(8, 110, 135)
    val amber get() = if (dark) Color.rgb(255, 176, 32) else Color.rgb(150, 84, 0)
    val good get() = if (dark) Color.rgb(120, 255, 150) else Color.rgb(16, 120, 50)
    val bad get() = if (dark) Color.rgb(255, 90, 90) else Color.rgb(190, 30, 30)
    val hudPanel get() = if (dark) Color.argb(90, 0, 0, 0) else Color.argb(170, 255, 255, 255)
    val hudText get() = if (dark) Color.WHITE else Color.rgb(16, 28, 40)
    val hudShadow get() = if (dark) Color.BLACK else Color.WHITE
    val dialogTheme get() = if (dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
    val activityTheme get() = if (dark) android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen else android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen
}

/**
 * Boot sequence: the name assembles, a scan line sweeps, status lines type out, progress bar, version.
 * Full: ~2.8 s (first launch and after an update). Quick: 1 s. Tap anywhere to skip.
 */
@SuppressLint("ViewConstructor")
class BootView(context: Context, private val full: Boolean, private val version: String, private val onDone: () -> Unit) : View(context) {
    private val start = SystemClock.uptimeMillis()
    private val duration = if (full) 2800f else 1000f
    private var done = false
    private val dp = resources.displayMetrics.density
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); textSize = 34 * dp }
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textSize = 13 * dp }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val name = "GABRIEL FPV SIM"
    private val lines = listOf(
        "INITIALIZING FLIGHT CORE ........ OK",
        "LOADING HOLO SCANS: NEO / AVATA .. OK",
        "PRE-FLIGHT: PROPS GUARDED ........ OK",
        "CONTROLLER LINK ............ STANDBY",
    )

    init { isClickable = true; contentDescription = "Starting Gabriel FPV Sim. Tap to skip." }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) finish()
        return true
    }

    private fun finish() { if (!done) { done = true; onDone() } }

    override fun onDraw(c: Canvas) {
        val t = ((SystemClock.uptimeMillis() - start) / duration).coerceIn(0f, 1f)
        val w = width.toFloat(); val h = height.toFloat()
        val fade = if (t > 0.88f) 1f - (t - 0.88f) / 0.12f else 1f
        val a = (255 * fade).toInt()
        c.drawColor(Color.argb(a, Color.red(Palette.bg), Color.green(Palette.bg), Color.blue(Palette.bg)))
        val acc = Palette.accent
        if (full) {
            // faint grid + one scan line sweeping down
            fill.color = Color.argb((28 * fade).toInt(), Color.red(acc), Color.green(acc), Color.blue(acc)); fill.strokeWidth = 1 * dp
            var x = 0f; while (x < w) { c.drawLine(x, 0f, x, h, fill); x += 40 * dp }
            var y = 0f; while (y < h) { c.drawLine(0f, y, w, y, fill); y += 40 * dp }
            val sy = h * min(1f, t * 1.3f)
            fill.color = Color.argb((120 * fade).toInt(), Color.red(acc), Color.green(acc), Color.blue(acc)); fill.strokeWidth = 2 * dp
            c.drawLine(0f, sy, w, sy, fill)
        }
        // name assembles letter by letter
        val nameT = (t / (if (full) 0.35f else 0.5f)).coerceIn(0f, 1f)
        val tw = title.measureText(name); var x = (w - tw) / 2; val ny = h * 0.36f
        for ((i, ch) in name.withIndex()) {
            val la = ((nameT * name.length - i) * 1.5f).coerceIn(0f, 1f)
            title.color = Color.argb((255 * la * fade).toInt(), Color.red(acc), Color.green(acc), Color.blue(acc))
            c.drawText(ch.toString(), x, ny + (1f - la) * 14 * dp, title)
            x += title.measureText(ch.toString())
        }
        mono.color = Color.argb(a, Color.red(Palette.amber), Color.green(Palette.amber), Color.blue(Palette.amber))
        val by = "Created by Mark Dave"; c.drawText(by, (w - mono.measureText(by)) / 2, ny + 26 * dp, mono)
        // status lines type out
        if (full) {
            mono.color = Color.argb(a, Color.red(Palette.subText), Color.green(Palette.subText), Color.blue(Palette.subText))
            val lx = w / 2 - 150 * dp
            for ((i, line) in lines.withIndex()) {
                val lt = ((t - 0.25f - i * 0.13f) / 0.13f).coerceIn(0f, 1f)
                if (lt > 0f) c.drawText(line.substring(0, (line.length * lt).toInt()), lx, ny + (60 + i * 20) * dp, mono)
            }
        }
        // progress bar + version
        val bw = min(w * 0.5f, 320 * dp); val bx = (w - bw) / 2; val bY = h * 0.82f
        fill.style = Paint.Style.STROKE; fill.strokeWidth = 1.5f * dp
        fill.color = Color.argb((160 * fade).toInt(), Color.red(acc), Color.green(acc), Color.blue(acc))
        c.drawRect(bx, bY, bx + bw, bY + 8 * dp, fill)
        fill.style = Paint.Style.FILL
        c.drawRect(bx, bY, bx + bw * min(1f, t / 0.9f), bY + 8 * dp, fill)
        fill.style = Paint.Style.STROKE
        mono.color = Color.argb(a, Color.red(Palette.subText), Color.green(Palette.subText), Color.blue(Palette.subText))
        c.drawText("v$version", bx, bY + 26 * dp, mono)
        val skip = "Tap to skip"; c.drawText(skip, bx + bw - mono.measureText(skip), bY + 26 * dp, mono)
        if (t >= 1f) finish() else postInvalidateOnAnimation()
    }
}

/** HUD tap effect: a ripple (and in Full, a lock-on bracket) where the finger touches. Never takes the touch. */
class TouchFxLayer(context: Context) : View(context) {
    private class Tap(val x: Float, val y: Float, val t0: Long)
    private val taps = ArrayList<Tap>()
    private val dp = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun tap(x: Float, y: Float) {
        if (Fx.level == Fx.OFF) return
        taps.add(Tap(x, y, SystemClock.uptimeMillis()))
        if (taps.size > 8) taps.removeAt(0)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        taps.removeAll { now - it.t0 > 450 }
        val acc = Palette.accent
        for (t in taps) {
            val a = (now - t.t0) / 450f
            p.color = Color.argb((200 * (1f - a)).toInt(), Color.red(acc), Color.green(acc), Color.blue(acc))
            p.strokeWidth = 2 * dp
            c.drawCircle(t.x, t.y, (8 + 34 * a) * dp, p)
            if (Fx.level == Fx.FULL) {
                val s = (24 - 8 * a) * dp; val l = 7 * dp
                for (sx in floatArrayOf(-1f, 1f)) for (sy in floatArrayOf(-1f, 1f)) {
                    val cx = t.x + sx * s; val cy = t.y + sy * s
                    c.drawLine(cx, cy, cx - sx * l, cy, p); c.drawLine(cx, cy, cx, cy - sy * l, p)
                }
            }
        }
        if (taps.isNotEmpty()) postInvalidateOnAnimation()
    }
}
