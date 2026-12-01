package com.markdave.fpvsim

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity(), FpvGlRenderer.Listener {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var byteMap: ByteMap
    private lateinit var usb: DjiUsbHidManager
    private lateinit var sound: SoundStudio
    private lateinit var renderer: FpvGlRenderer
    private lateinit var glView: GLSurfaceView
    private lateinit var hud: HudOverlayView
    private lateinit var tuner: ByteTunerPanel
    private lateinit var title: View
    private lateinit var bar: View
    private lateinit var exitVr: Button
    private lateinit var usbBtn: Button
    private lateinit var tierBtn: Button
    private lateinit var rateBtn: Button
    private lateinit var recBtn: Button
    private lateinit var scenarioSpinner: Spinner
    private var coop: CoopLink? = null
    private var phoneLink: RemoteControllerLink? = null
    private var recording = false
    private var lastUsbActive = false
    private var pendingSoundEvent: SoundEvent? = null
    private var soundDialogRefresh: (() -> Unit)? = null

    private val dp by lazy { resources.displayMetrics.density }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        byteMap = ByteMap(this)
        sound = SoundStudio(this)
        usb = DjiUsbHidManager(this, byteMap) { msg, connected ->
            ui.post {
                hud.message(msg)
                if (connected) sound.play(SoundEvent.CONNECT)
                updateUsbButton()
            }
        }
        renderer = FpvGlRenderer(this, this)
        renderer.requestedScenario = Scenario.values()[prefs.getInt("scenario", 0).coerceIn(0, Scenario.values().size - 1)]
        renderer.requestedTier = GapTier.values()[prefs.getInt("tier", 1).coerceIn(0, 2)]
        renderer.rateMode = RateMode.values()[prefs.getInt("rate", 1).coerceIn(0, 2)]
        Scenarios.carsFast = prefs.getBoolean("carsFast", false)

        val root = FrameLayout(this)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(RecordableConfigChooser())
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        root.addView(glView, FrameLayout.LayoutParams(-1, -1))
        hud = HudOverlayView(this).apply { showFraming = prefs.getBoolean("framing", true) }
        root.addView(hud, FrameLayout.LayoutParams(-1, -1))

        bar = buildControlBar()
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        tuner = ByteTunerPanel(this, usb, byteMap).apply { visibility = View.GONE }
        root.addView(tuner, FrameLayout.LayoutParams((380 * dp).toInt(), -1, Gravity.START).apply { topMargin = (48 * dp).toInt() })

        exitVr = button("Exit VR") { setVr(false) }.apply { visibility = View.GONE }
        root.addView(exitVr, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        title = buildTitleScreen()
        root.addView(title, FrameLayout.LayoutParams(-1, -1))

        setContentView(root)
        usb.register()
        handleUsbIntent(intent)
        ui.post(statusTick)
    }

    // ------------------------------------------------------------------ UI building
    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 12f; isAllCaps = false; setTextColor(Color.WHITE)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
        background = GradientDrawable().apply { setColor(Color.argb(150, 20, 28, 40)); cornerRadius = 8 * dp; setStroke((1 * dp).toInt(), Color.argb(90, 255, 255, 255)) }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (5 * dp).toInt() }
    }

    private fun buildControlBar(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * dp).toInt(), (5 * dp).toInt(), (6 * dp).toInt(), (5 * dp).toInt())
        }
        usbBtn = button("USB: off · Connect OTG") { connectOtg() }
        row.addView(usbBtn)

        scenarioSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, Scenario.values().map { it.label })
            setSelection(renderer.requestedScenario.ordinal)
            background = GradientDrawable().apply { setColor(Color.argb(150, 20, 28, 40)); cornerRadius = 8 * dp }
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    (v as? TextView)?.setTextColor(Color.WHITE)
                    val s = Scenario.values()[pos]
                    if (renderer.requestedScenario != s) {
                        renderer.requestedScenario = s
                        prefs.edit().putInt("scenario", pos).apply()
                    }
                    updateTierButton()
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (5 * dp).toInt() }
        }
        row.addView(scenarioSpinner)

        tierBtn = button("") { cycleTier() }
        row.addView(tierBtn)
        rateBtn = button("") { cycleRate() }
        row.addView(rateBtn)
        row.addView(button("Zero / Calibrate") { calibrate() })
        row.addView(button("Reset Position") { renderer.resetRequested = true; sound.play(SoundEvent.START) })
        recBtn = button("● REC") { toggleRecording() }
        row.addView(recBtn)
        row.addView(button("Grid") {
            hud.showFraming = !hud.showFraming
            prefs.edit().putBoolean("framing", hud.showFraming).apply()
        })
        row.addView(button("VR") { setVr(true) })
        row.addView(button("Bytes") { toggleTuner() })
        row.addView(button("Menu") { showTitle(true) })
        updateTierButton(); updateRateButton()
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    private fun buildTitleScreen(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(225, 8, 12, 20))
            isClickable = true
        }
        col.addView(TextView(this).apply {
            text = "FPV MOTION SIM"; textSize = 34f; setTextColor(Color.rgb(56, 217, 245)); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        })
        col.addView(TextView(this).apply {
            text = "Cinematic gap, chase & event practice for DJI RC Motion 3"; textSize = 14f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
        })
        col.addView(TextView(this).apply {
            text = "Created by Mark Dave"; textSize = 15f; setTextColor(Color.rgb(255, 176, 32)); gravity = Gravity.CENTER
            setPadding(0, (6 * dp).toInt(), 0, (12 * dp).toInt())
        })
        val buttons = LinearLayout(this).apply { gravity = Gravity.CENTER }
        buttons.addView(button("  FLY  ") { showTitle(false) }.apply { textSize = 18f })
        buttons.addView(button("Phone Controller") { showPhoneControllerDialog() })
        buttons.addView(button("Wi-Fi Co-op") { showCoopDialog() })
        buttons.addView(button("Sound Studio") { showSoundStudio() })
        buttons.addView(button("Share App (QR)") { showShareDialog() })
        buttons.addView(button("Credits") { showCredits() })
        col.addView(buttons)
        col.addView(TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME}"; textSize = 13f; setTextColor(Color.GRAY); gravity = Gravity.CENTER
            setPadding(0, (14 * dp).toInt(), 0, 0)
        })
        // Optional artwork: drop app/src/main/assets/title_bg.jpg into the repo (see ART_PROMPTS.md).
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.rgb(8, 12, 20)) }
        try {
            assets.open("title_bg.jpg").use { stream ->
                frame.addView(ImageView(this).apply {
                    setImageBitmap(BitmapFactory.decodeStream(stream)); scaleType = ImageView.ScaleType.CENTER_CROP
                }, FrameLayout.LayoutParams(-1, -1))
                col.setBackgroundColor(Color.argb(150, 8, 12, 20))
            }
        } catch (_: Exception) {}
        frame.addView(col, FrameLayout.LayoutParams(-1, -1))
        return frame
    }

    private fun showTitle(show: Boolean) {
        title.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) sound.play(SoundEvent.START)
    }

    // ------------------------------------------------------------------ actions
    private fun connectOtg() {
        if (usb.isConnected) { usb.close(); updateUsbButton(); hud.message("USB disconnected"); return }
        if (usb.autoConnect()) return
        val devices = usb.listDevices()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Pick the controller")
            .setItems(devices.map { usb.describe(it) }.toTypedArray()) { _, which -> usb.connect(devices[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateUsbButton() {
        if (RemoteInput.active) {
            usbBtn.text = "Phone ✓ ${RemoteInput.hz} Hz"
            usbBtn.setTextColor(Color.rgb(120, 255, 150))
            return
        }
        val active = ControllerState.usbActive
        usbBtn.text = when {
            usb.isConnected && active -> "USB ✓ ${usb.packetsPerSecond} Hz"
            usb.isConnected -> "USB open · no data"
            else -> "USB: off · Connect OTG"
        }
        usbBtn.setTextColor(if (active) Color.rgb(120, 255, 150) else Color.WHITE)
    }

    private fun cycleTier() {
        when (renderer.requestedScenario) {
            Scenario.GAPS -> {
                val t = GapTier.values()[(renderer.requestedTier.ordinal + 1) % 3]
                renderer.requestedTier = t
                prefs.edit().putInt("tier", t.ordinal).apply()
            }
            Scenario.CAR_CHASE -> {
                Scenarios.carsFast = !Scenarios.carsFast
                prefs.edit().putBoolean("carsFast", Scenarios.carsFast).apply()
            }
            else -> {}
        }
        updateTierButton()
    }

    private fun updateTierButton() {
        when (renderer.requestedScenario) {
            Scenario.GAPS -> { tierBtn.visibility = View.VISIBLE; tierBtn.text = "Gap: ${renderer.requestedTier.label}" }
            Scenario.CAR_CHASE -> { tierBtn.visibility = View.VISIBLE; tierBtn.text = if (Scenarios.carsFast) "Cars: Fast" else "Cars: Slow" }
            else -> tierBtn.visibility = View.GONE
        }
    }

    private fun cycleRate() {
        val r = RateMode.values()[(renderer.rateMode.ordinal + 1) % 3]
        renderer.rateMode = r
        prefs.edit().putInt("rate", r.ordinal).apply()
        updateRateButton()
    }

    private fun updateRateButton() { rateBtn.text = "Rate: ${renderer.rateMode.label}" }

    private fun calibrate() {
        if (RemoteInput.active) { hud.message("Tap Zero / Level on the controller phone"); return }
        val p = usb.lastPacket
        if (usb.isConnected && p.isNotEmpty()) {
            byteMap.zeroFrom(p)
            hud.message("Level set. Hold steady = flying straight.")
        } else {
            hud.message("Connect the controller first (touch sticks are always level)")
        }
    }

    private fun toggleRecording() {
        renderer.recordRequest = if (recording) -1 else 1
    }

    private fun toggleTuner() {
        if (tuner.visibility == View.VISIBLE) tuner.visibility = View.GONE
        else { tuner.visibility = View.VISIBLE; tuner.start() }
    }

    private fun setVr(on: Boolean) {
        renderer.vrMode = on; hud.vrMode = on
        bar.visibility = if (on) View.GONE else View.VISIBLE
        exitVr.visibility = if (on) View.VISIBLE else View.GONE
        if (on) tuner.visibility = View.GONE
    }

    private val statusTick = object : Runnable {
        override fun run() {
            updateUsbButton()
            val active = ControllerState.usbActive
            hud.touchEnabled = !active && !RemoteInput.active
            if (active != lastUsbActive) {
                lastUsbActive = active
                if (!active) { TouchInput.throttle = 0f }
            }
            val c = coop
            hud.coopText = when {
                c == null -> ""
                c.peerFresh() -> if (c.isHost) "CO-OP: hosting · friend connected" else "CO-OP: joined host"
                else -> if (c.isHost) "CO-OP: hosting · waiting" else "CO-OP: searching"
            }
            ui.postDelayed(this, 250)
        }
    }

    // ------------------------------------------------------------------ dialogs
    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun showCredits() {
        dialog().setTitle("Credits")
            .setMessage(
                "FPV Motion Sim  v${BuildConfig.VERSION_NAME}\n\n" +
                    "Created by Mark Dave\n\n" +
                    "Concept, scenarios and flight practice design: Mark Dave\n" +
                    "Built with Kotlin and OpenGL ES 3.0\n" +
                    "QR codes: ZXing (Apache License 2.0)\n\n" +
                    "Not affiliated with or endorsed by DJI."
            )
            .setPositiveButton("OK", null).show()
    }

    private fun showShareDialog() {
        val url = BuildConfig.DOWNLOAD_URL
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, (10 * dp).toInt(), 0, 0) }
        col.addView(ImageView(this).apply { setImageBitmap(QrUtil.bitmap(url, 600)) }, LinearLayout.LayoutParams((220 * dp).toInt(), (220 * dp).toInt()))
        col.addView(TextView(this).apply {
            text = "Scan to download the latest FPV Motion Sim\n$url"; textSize = 11f; gravity = Gravity.CENTER; setTextColor(Color.LTGRAY)
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), 0)
        })
        dialog().setTitle("Share FPV Motion Sim").setView(col)
            .setPositiveButton("Share link") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "FPV Motion Sim by Mark Dave: $url")
                }, "Share"))
            }
            .setNegativeButton("Close", null).show()
    }

    private fun showPhoneControllerDialog() {
        val ips = RemoteControllerLink.localIps().joinToString("  ")
        dialog().setTitle("Phone Controller")
            .setMessage(
                "Fly with a second phone as the controller (no internet needed).\n\n" +
                    "1. Put both phones on the same Wi-Fi, or connect one to the other's hotspot.\n" +
                    "2. Open FPV Motion Sim on the second phone → Phone Controller → This phone is the controller.\n" +
                    "3. Keep this phone on the simulator. It connects by itself.\n\n" +
                    "If it doesn't find this phone, type this IP on the controller: $ips"
            )
            .setPositiveButton("This phone is the controller") { _, _ -> startActivity(Intent(this, ControllerActivity::class.java)) }
            .setNegativeButton("Close", null).show()
    }

    private fun showCoopDialog() {
        val c = coop
        val items = if (c == null) arrayOf("Host a session (this phone)", "Join (find host automatically)", "Join by typing host IP")
        else arrayOf("Leave co-op")
        dialog().setTitle("Wi-Fi Co-op (no internet needed)")
            .setMessage(if (c == null) "Both phones on the same Wi-Fi, or the friend connects to the host phone's hotspot." else null)
            .setItems(items) { _, which ->
                if (c != null) { stopCoop(); return@setItems }
                when (which) {
                    0 -> startCoop(true, null)
                    1 -> startCoop(false, null)
                    2 -> askHostIp()
                }
            }
            .setNegativeButton("Close", null).show()
    }

    private fun askHostIp() {
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_PHONE; setText("192.168.") }
        dialog().setTitle("Host IP address").setView(input)
            .setPositiveButton("Join") { _, _ -> startCoop(false, input.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun startCoop(host: Boolean, ip: String?) {
        stopCoop()
        val link = CoopLink(this, host,
            onEvent = { msg -> ui.post { hud.message(msg); Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() } },
            onHostScene = { scen, tier -> ui.post { applyHostScene(scen, tier) } })
        coop = link
        renderer.coop = link
        link.start(ip)
        if (host) {
            val ips = link.localIps().joinToString("\n")
            dialog().setTitle("Hosting")
                .setMessage("Tell your friend to tap Wi-Fi Co-op → Join.\nIf auto-find fails, they can type one of these IPs:\n\n$ips")
                .setPositiveButton("OK", null).show()
        }
    }

    private fun applyHostScene(scen: Int, tier: Int) {
        val s = Scenario.values().getOrNull(scen) ?: return
        renderer.requestedTier = GapTier.values().getOrNull(tier) ?: renderer.requestedTier
        renderer.requestedScenario = s
        scenarioSpinner.setSelection(scen)
        updateTierButton()
    }

    private fun stopCoop() {
        coop?.stop(); coop = null; renderer.coop = null
    }

    private fun showSoundStudio() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), 0) }
        val refreshers = ArrayList<() -> Unit>()
        for (e in SoundEvent.values()) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            val label = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; width = (170 * dp).toInt() }
            val rec = button("") { toggleSoundRecording(e) }
            row.addView(label); row.addView(rec)
            row.addView(button("▶ Play") { sound.play(e) })
            row.addView(button("Reset") { sound.reset(e); soundDialogRefresh?.invoke() })
            refreshers.add {
                label.text = e.label + if (sound.hasCustom(e)) "  (your voice)" else "  (built-in)"
                rec.text = if (sound.recordingEvent == e) "■ Stop" else "● Record"
            }
            col.addView(row)
        }
        soundDialogRefresh = { refreshers.forEach { it() } }
        soundDialogRefresh?.invoke()
        dialog().setTitle("Sound Studio - record your own sounds")
            .setView(android.widget.ScrollView(this).apply { addView(col) })
            .setPositiveButton("Done") { _, _ -> sound.stopRecording() }
            .setOnDismissListener { sound.stopRecording(); soundDialogRefresh = null }
            .show()
    }

    private fun toggleSoundRecording(e: SoundEvent) {
        if (sound.recordingEvent == e) {
            hud.message(if (sound.stopRecording()) "Saved sound for ${e.label}" else "Recording too short")
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingSoundEvent = e
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            return
        } else if (!sound.startRecording(e)) {
            Toast.makeText(this, "Could not start the microphone", Toast.LENGTH_SHORT).show()
        }
        soundDialogRefresh?.invoke()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val e = pendingSoundEvent
        pendingSoundEvent = null
        if (requestCode == 7 && e != null && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) toggleSoundRecording(e)
    }

    // ------------------------------------------------------------------ renderer callbacks (GL thread)
    override fun onSceneReady(s: Scenario) { ui.post { hud.message("${s.label} loaded") } }

    override fun onGapCleared(label: String) {
        ui.post {
            hud.flash(true); hud.message("✓ $label")
            sound.play(if (Telemetry.streak > 0 && Telemetry.streak % 5 == 0) SoundEvent.STREAK else SoundEvent.GAP_CLEAR)
        }
    }

    override fun onGapMissed(label: String) { ui.post { hud.flash(false); hud.message("✗ $label - clipped") } }

    override fun onClip() { ui.post { hud.flash(false); sound.play(SoundEvent.CLIP) } }

    override fun onRecordingChanged(recording: Boolean, message: String?) {
        ui.post {
            this.recording = recording
            hud.recording = recording
            if (recording) hud.recordStartMs = System.currentTimeMillis()
            recBtn.text = if (recording) "■ STOP" else "● REC"
            recBtn.setTextColor(if (recording) Color.rgb(255, 90, 90) else Color.WHITE)
            sound.play(SoundEvent.REC)
            message?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        }
    }

    // ------------------------------------------------------------------ lifecycle
    private fun handleUsbIntent(i: Intent?) {
        if (i?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) usb.deviceFrom(i)?.let { usb.onDeviceAttached(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        glView.onResume()
        usb.reconnectIfPermitted()
        phoneLink = RemoteControllerLink(
            onReset = { renderer.resetRequested = true },
            onEvent = { msg -> ui.post { hud.message(msg); if (msg == "Phone controller connected") sound.play(SoundEvent.CONNECT) } },
        ).also { it.start() }
    }

    override fun onPause() {
        phoneLink?.stop(); phoneLink = null
        glView.queueEvent { renderer.stopRecordingNow() }
        glView.onPause()
        sound.stopRecording()
        super.onPause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        stopCoop()
        usb.unregister()
        usb.shutdown()
        sound.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        }
    }
}
