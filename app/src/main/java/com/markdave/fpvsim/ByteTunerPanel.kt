package com.markdave.fpvsim

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Live hex/decimal inspector of bytes [0..31] plus +/- tuners for each byte offset.
 * Wiggle one control at a time and watch which byte changes, then move that field's offset onto it.
 */
class ByteTunerPanel(
    context: Context,
    private val usb: DjiUsbHidManager,
    private val map: ByteMap,
) : ScrollView(context) {

    private val dp = resources.displayMetrics.density
    private val hex = TextView(context)
    private val decoded = TextView(context)
    private val header = TextView(context)
    private val valueViews = HashMap<String, TextView>()
    private val updater = object : Runnable {
        override fun run() {
            refresh()
            if (isShown) postDelayed(this, 66)
        }
    }

    private var invertButtons: Pair<Button, Button>? = null

    private val fieldColors = mapOf(
        "Trigger" to Color.rgb(255, 170, 0), "Pitch" to Color.rgb(0, 170, 255), "Roll" to Color.rgb(170, 90, 255),
        "Joy X" to Color.rgb(0, 200, 120), "Joy Y" to Color.rgb(230, 60, 120),
    )

    init {
        setBackgroundColor(Color.argb(215, 10, 14, 22))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt()) }
        addView(col)
        header.setTextColor(Color.WHITE); header.textSize = 13f; header.typeface = Typeface.DEFAULT_BOLD
        col.addView(header)
        hex.setTextColor(Color.rgb(200, 230, 255)); hex.typeface = Typeface.MONOSPACE; hex.textSize = 11f
        col.addView(hex)
        decoded.setTextColor(Color.rgb(160, 255, 180)); decoded.typeface = Typeface.MONOSPACE; decoded.textSize = 11f
        col.addView(decoded)

        col.addView(row("Trigger", "u8", { map.trigger }) { map.trigger = it })
        col.addView(row("Pitch", "i16 LE", { map.pitch }) { map.pitch = it })
        col.addView(row("Roll", "i16 LE", { map.roll }) { map.roll = it })
        col.addView(row("Joy X", "i8", { map.joyX }) { map.joyX = it })
        col.addView(row("Joy Y", "i8", { map.joyY }) { map.joyY = it })

        val scaleRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val scaleLabel = TextView(context).apply { setTextColor(Color.WHITE); textSize = 12f }
        fun showScale() { scaleLabel.text = "IMU scale %.5f °/count".format(map.imuDegPerCount) }
        showScale()
        scaleRow.addView(small("÷") { map.imuDegPerCount /= 1.25f; map.save(); showScale() })
        scaleRow.addView(small("×") { map.imuDegPerCount *= 1.25f; map.save(); showScale() })
        scaleRow.addView(scaleLabel)
        col.addView(scaleRow)

        val inv = LinearLayout(context)
        val invP = small("") { map.invertPitch = !map.invertPitch; map.save(); updateInvert() }
        val invR = small("") { map.invertRoll = !map.invertRoll; map.save(); updateInvert() }
        inv.addView(invP); inv.addView(invR)
        col.addView(inv)
        invertButtons = invP to invR
        updateInvert()

        col.addView(TextView(context).apply {
            setTextColor(Color.LTGRAY); textSize = 10f
            text = "Tip: move one control at a time and watch which byte changes. Set its offset there.\n" +
                "Hold the controller level and tap Zero / Calibrate to set the IMU baseline. All settings save automatically."
        })
    }

    private fun updateInvert() {
        invertButtons?.first?.text = if (map.invertPitch) "Pitch: inverted" else "Pitch: normal"
        invertButtons?.second?.text = if (map.invertRoll) "Roll: inverted" else "Roll: normal"
    }

    private fun small(label: String, onClick: () -> Unit) = Button(context).apply {
        text = label; textSize = 11f; minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        setOnClickListener { onClick() }
    }

    private fun row(name: String, type: String, get: () -> Int, set: (Int) -> Unit): LinearLayout {
        val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val label = TextView(context).apply {
            text = "$name ($type)"; setTextColor(fieldColors[name] ?: Color.WHITE); textSize = 12f
            width = (110 * dp).toInt()
        }
        val value = TextView(context).apply { setTextColor(Color.WHITE); textSize = 13f; width = (40 * dp).toInt(); gravity = Gravity.CENTER }
        valueViews[name] = value
        fun show() { value.text = "[${get()}]" }
        show()
        r.addView(label)
        r.addView(small("−") { set((get() - 1).coerceIn(0, 31)); map.save(); show() })
        r.addView(value)
        r.addView(small("+") { set((get() + 1).coerceIn(0, 31)); map.save(); show() })
        return r
    }

    fun start() { removeCallbacks(updater); post(updater) }

    private fun refresh() {
        val p = usb.lastPacket
        header.text = if (usb.isConnected) "USB live: ${p.size} bytes  ${usb.packetsPerSecond} Hz" else "USB not connected - showing last packet"
        val sb = SpannableStringBuilder()
        val owner = HashMap<Int, Int>()
        fun mark(i: Int, n: Int, c: Int) { for (k in i until i + n) owner[k] = c }
        mark(map.trigger, 1, fieldColors["Trigger"]!!); mark(map.pitch, 2, fieldColors["Pitch"]!!)
        mark(map.roll, 2, fieldColors["Roll"]!!); mark(map.joyX, 1, fieldColors["Joy X"]!!); mark(map.joyY, 1, fieldColors["Joy Y"]!!)
        for (rowStart in 0 until 32 step 8) {
            sb.append("%02d ".format(rowStart))
            for (i in rowStart until rowStart + 8) {
                val start = sb.length
                sb.append(if (i < p.size) "%02X".format(p[i].toInt() and 0xFF) else "--")
                owner[i]?.let { sb.setSpan(BackgroundColorSpan(Color.argb(140, Color.red(it), Color.green(it), Color.blue(it))), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                sb.append(' ')
            }
            sb.append(" | ")
            for (i in rowStart until rowStart + 8) sb.append(if (i < p.size) "%4d".format(p[i].toInt() and 0xFF) else "   -")
            sb.append('\n')
        }
        hex.text = sb
        decoded.text = "THR %.2f  PIT %+.1f°  ROL %+.1f°  JX %+.2f  JY %+.2f".format(
            ControllerState.throttle, ControllerState.pitchDeg, ControllerState.rollDeg, ControllerState.joyX, ControllerState.joyY)
    }
}
