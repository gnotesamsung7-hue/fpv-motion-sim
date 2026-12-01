package com.markdave.fpvsim

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Turns this phone into a DJI-Motion-style controller for the simulator phone.
 * Hold it screen up with the top pointing forward: tilt forward = dive, roll = bank/turn.
 * Right thumb: trigger (springs back). Left thumb: mini joystick (altitude / slide).
 */
class ControllerActivity : Activity(), SensorEventListener {

    private val ui = Handler(Looper.getMainLooper())
    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var status: TextView
    private lateinit var pad: PadView
    private lateinit var sensors: SensorManager

    private var scope: CoroutineScope? = null
    private var socket: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null
    @Volatile private var simAddr: InetAddress? = null
    @Volatile private var manualIp: InetAddress? = null
    @Volatile private var lastBeaconMs = 0L
    @Volatile private var resetCounter = 0

    // Tilt
    private val g = FloatArray(3)
    private var haveGravity = false
    private var usingAccel = false
    private var zeroPitch = 0f
    private var zeroRoll = 0f
    private var zeroPending = true
    @Volatile private var pitchDeg = 0f
    @Volatile private var rollDeg = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sensors = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 12, 20))
            setPadding((12 * dp).toInt(), (24 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
        }
        col.addView(TextView(this).apply {
            text = "FPV Motion Sim · Phone Controller"; textSize = 18f; setTextColor(Color.rgb(56, 217, 245))
        })
        status = TextView(this).apply { textSize = 13f; setTextColor(Color.WHITE); setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt()) }
        col.addView(status)
        col.addView(TextView(this).apply {
            textSize = 12f; setTextColor(Color.LTGRAY)
            text = "Hold it like the Motion 3: screen up, top pointing forward.\n" +
                "Tilt forward = dive · roll wrist = bank & turn · right thumb = trigger · left thumb = altitude / slide.\n" +
                "Hold it level and tap Zero / Level before flying."
        })
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt()) }
        row.addView(button("Zero / Level") { zeroPending = true })
        row.addView(button("Reset drone") { resetCounter = (resetCounter + 1) and 0x7F })
        row.addView(button("Type sim IP") { askIp() })
        col.addView(row)
        pad = PadView(this)
        col.addView(pad, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(col)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 13f; isAllCaps = false; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(Color.rgb(28, 40, 58)); cornerRadius = 8 * dp }
        setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (8 * dp).toInt() }
        setOnClickListener { onClick() }
    }

    private fun askIp() {
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_PHONE; setText(manualIp?.hostAddress ?: "192.168.") }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Simulator phone IP")
            .setMessage("Shown on the simulator phone under Menu → Phone Controller.")
            .setView(input)
            .setPositiveButton("Use") { _, _ ->
                val text = input.text.toString().trim()
                scope?.launch { manualIp = try { InetAddress.getByName(text) } catch (_: Exception) { null } }
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ sensors
    override fun onResume() {
        super.onResume()
        val gravity = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
        usingAccel = gravity == null
        val s = gravity ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (s != null) sensors.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        startNetwork()
        ui.post(statusTick)
    }

    override fun onPause() {
        sensors.unregisterListener(this)
        stopNetwork()
        ui.removeCallbacks(statusTick)
        super.onPause()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (usingAccel && haveGravity) {
            for (i in 0..2) g[i] += (e.values[i] - g[i]) * 0.2f   // low-pass raw accelerometer
        } else {
            for (i in 0..2) g[i] = e.values[i]
        }
        haveGravity = true
        // Android axes: x = right edge, y = top edge, z = out of the screen.
        val rawPitch = Math.toDegrees(atan2(g[1].toDouble(), g[2].toDouble())).toFloat()
        val rawRoll = -Math.toDegrees(atan2(g[0].toDouble(), hypot(g[1].toDouble(), g[2].toDouble()))).toFloat()
        if (zeroPending) { zeroPitch = rawPitch; zeroRoll = rawRoll; zeroPending = false }
        pitchDeg = wrap(rawPitch - zeroPitch)
        rollDeg = wrap(rawRoll - zeroRoll)
    }

    private fun wrap(a: Float): Float { var v = a; while (v > 180f) v -= 360f; while (v < -180f) v += 360f; return v }

    // ------------------------------------------------------------------ network
    private fun startNetwork() {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        lock = wifi.createMulticastLock("fpvsim-pad").apply { setReferenceCounted(false); acquire() }
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        sc.launch {
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true; broadcast = true; soTimeout = 300
                    bind(InetSocketAddress(RemoteControllerLink.PORT))
                }
            } catch (_: Exception) { return@launch }
            launch { receiveLoop() }
            while (isActive) {
                val s = socket ?: break
                val target = manualIp ?: simAddr
                if (target != null) {
                    val data = ByteBuffer.allocate(RemoteControllerLink.PAD_PACKET_SIZE)
                        .putInt(RemoteControllerLink.MAGIC_PAD).put(3)
                        .putFloat(pad.trigger).putFloat(pitchDeg).putFloat(rollDeg)
                        .putFloat(pad.joyX).putFloat(pad.joyY).put(resetCounter.toByte()).array()
                    try { s.send(DatagramPacket(data, data.size, target, RemoteControllerLink.PORT)) } catch (_: Exception) {}
                }
                delay(16)
            }
        }
    }

    private fun receiveLoop() {
        val buf = ByteArray(16)
        val own = RemoteControllerLink.localIps().toSet()
        while (scope?.isActive == true) {
            val s = socket ?: break
            val p = DatagramPacket(buf, buf.size)
            try { s.receive(p) } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            if (p.length < 5 || (p.address.hostAddress ?: "") in own) continue
            val bb = ByteBuffer.wrap(buf, 0, p.length)
            if (bb.int == RemoteControllerLink.MAGIC_SIM) {
                simAddr = p.address
                lastBeaconMs = System.currentTimeMillis()
            }
        }
    }

    private fun stopNetwork() {
        scope?.cancel(); scope = null
        socket?.close(); socket = null
        try { lock?.release() } catch (_: Exception) {}
    }

    private val statusTick = object : Runnable {
        override fun run() {
            val connected = System.currentTimeMillis() - lastBeaconMs < 3000
            status.text = when {
                connected -> "✓ Connected to simulator ${simAddr?.hostAddress}"
                manualIp != null -> "Sending to ${manualIp?.hostAddress} (no reply yet)"
                else -> "Searching for the simulator phone… Same Wi-Fi or hotspot, and FPV Motion Sim open on it."
            }
            status.setTextColor(if (connected) Color.rgb(120, 255, 150) else Color.rgb(255, 200, 80))
            pad.pitch = pitchDeg; pad.roll = rollDeg
            pad.invalidate()
            ui.postDelayed(this, 100)
        }
    }

    /** Left: mini joystick (springs to center). Right: trigger bar (springs to 0). */
    private class PadView(context: Context) : View(context) {
        @Volatile var joyX = 0f
        @Volatile var joyY = 0f
        @Volatile var trigger = 0f
        var pitch = 0f
        var roll = 0f

        private val dp = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * dp; color = Color.argb(160, 255, 255, 255) }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15 * dp }
        private var joyPointer = -1
        private var trigPointer = -1
        private var trigStartY = 0f

        private val joyCx get() = width * 0.27f
        private val joyCy get() = height * 0.62f
        private val joyR get() = min(width * 0.22f, height * 0.25f)
        private val trigLeft get() = width * 0.62f
        private val trigRight get() = width * 0.95f
        private val trigTop get() = height * 0.22f
        private val trigBottom get() = height * 0.97f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val i = e.actionIndex
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val x = e.getX(i); val y = e.getY(i)
                    if (x < width * 0.55f && joyPointer < 0) joyPointer = e.getPointerId(i)
                    else if (x >= width * 0.55f && trigPointer < 0) { trigPointer = e.getPointerId(i); trigStartY = y }
                    move(e)
                }
                MotionEvent.ACTION_MOVE -> move(e)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    val id = e.getPointerId(i)
                    val all = e.actionMasked == MotionEvent.ACTION_CANCEL || e.actionMasked == MotionEvent.ACTION_UP
                    if (all || id == joyPointer) { joyPointer = -1; joyX = 0f; joyY = 0f }
                    if (all || id == trigPointer) { trigPointer = -1; trigger = 0f }
                }
            }
            invalidate()
            return true
        }

        private fun move(e: MotionEvent) {
            for (k in 0 until e.pointerCount) {
                val id = e.getPointerId(k); val x = e.getX(k); val y = e.getY(k)
                if (id == joyPointer) {
                    var dx = (x - joyCx) / joyR; var dy = (y - joyCy) / joyR
                    val len = hypot(dx, dy)
                    if (len > 1f) { dx /= len; dy /= len }
                    joyX = dx; joyY = -dy
                }
                if (id == trigPointer) {
                    // Slide the thumb up from where it landed: the further up, the more thrust.
                    trigger = ((trigStartY - y) / ((trigBottom - trigTop) * 0.7f)).coerceIn(0f, 1f)
                }
            }
        }

        override fun onDraw(c: Canvas) {
            // Tilt read-out
            c.drawText("PITCH %+4.0f°   ROLL %+4.0f°".format(pitch, roll), 12 * dp, 26 * dp, text)
            // Joystick
            fill.color = Color.argb(45, 255, 255, 255)
            c.drawCircle(joyCx, joyCy, joyR, fill); c.drawCircle(joyCx, joyCy, joyR, stroke)
            fill.color = Color.argb(170, 56, 217, 245)
            c.drawCircle(joyCx + joyX * joyR, joyCy - joyY * joyR, joyR * 0.33f, fill)
            c.drawText("ALT / SLIDE", joyCx - 45 * dp, joyCy - joyR - 10 * dp, text)
            // Trigger
            fill.color = Color.argb(45, 255, 255, 255)
            c.drawRoundRect(trigLeft, trigTop, trigRight, trigBottom, 14 * dp, 14 * dp, fill)
            c.drawRoundRect(trigLeft, trigTop, trigRight, trigBottom, 14 * dp, 14 * dp, stroke)
            val top = trigBottom - trigger * (trigBottom - trigTop)
            fill.color = Color.argb(200, 255, 176, 32)
            c.drawRoundRect(trigLeft, top, trigRight, trigBottom, 14 * dp, 14 * dp, fill)
            c.drawText("TRIGGER %3.0f%%".format(trigger * 100), trigLeft, trigTop - 10 * dp, text)
            c.drawText("slide thumb up", trigLeft + 6 * dp, trigBottom - 12 * dp, text)
        }
    }
}
