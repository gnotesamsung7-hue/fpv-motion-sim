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
import android.view.MotionEvent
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
    private lateinit var engageBtn: Button
    private lateinit var usbBtn: Button
    private lateinit var tierBtn: Button
    private lateinit var rateBtn: Button
    private lateinit var recBtn: Button
    private lateinit var viewBtn: Button
    private lateinit var droneBtn: Button
    private lateinit var raceBtn: Button
    private lateinit var camBtn: Button
    private lateinit var reframeBtn: Button
    private lateinit var reframeBar: View
    private lateinit var playBtn: Button
    private lateinit var rfRecBtn: Button
    private lateinit var fxLayer: TouchFxLayer
    private lateinit var holoBadge: TextView
    private var boot: BootView? = null
    private lateinit var scenarioSpinner: Spinner
    private var coop: CoopLink? = null
    private var phoneLink: RemoteControllerLink? = null
    private var recording = false
    private var lastUsbActive = false
    private var pendingSoundEvent: SoundEvent? = null
    private var soundDialogRefresh: (() -> Unit)? = null

    private val dp by lazy { resources.displayMetrics.density }

    override fun onCreate(savedInstanceState: Bundle?) {
        Palette.load(this)
        Fx.load(this)
        setTheme(Palette.activityTheme)          // light or dark before the first frame is drawn
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Palette.bg)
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
        prefs.getString("chaseCars", null)?.let { saved -> Scenarios.chaseCars = saved.split(",").filter { it in CarModels.NAMES } }
        Scenarios.chaseCount = prefs.getInt("chaseCount", 4)
        Scenarios.chaseTime = ChaseTime.values()[prefs.getInt("chaseTime", ChaseTime.GOLDEN.ordinal).coerceIn(0, 2)]
        Scenarios.qcTime = ChaseTime.values()[prefs.getInt("qcTime", 0).coerceIn(0, 2)]
        renderer.thirdPerson = viewPref(renderer.requestedScenario)
        renderer.drone = dronePref(renderer.requestedScenario)
        renderer.cam360 = prefs.getBoolean("cam360", true)
        renderer.holoDrone = prefs.getString("holoDrone", "neo") ?: "neo"
        @Suppress("DEPRECATION") windowManager.defaultDisplay.refreshRate.let { if (it > 20f) renderer.clock.period = 1f / it }

        val root = FrameLayout(this)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(RecordableConfigChooser())
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        root.addView(glView, FrameLayout.LayoutParams(-1, -1))
        glView.setOnTouchListener(lookTouch)
        hud = HudOverlayView(this).apply { showFraming = prefs.getBoolean("framing", true) }
        root.addView(hud, FrameLayout.LayoutParams(-1, -1))

        bar = buildControlBar()
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        reframeBar = buildReframeBar().apply { visibility = View.GONE }
        root.addView(reframeBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        tuner = ByteTunerPanel(this, usb, byteMap).apply { visibility = View.GONE }
        root.addView(tuner, FrameLayout.LayoutParams((380 * dp).toInt(), -1, Gravity.START).apply { topMargin = (48 * dp).toInt() })

        // ENGAGE: appears near the Death Star tunnel; tap to let the drone fly itself in, tap again to take over
        engageBtn = button("ENGAGE") { renderer.engageRequested = true }.apply {
            visibility = View.GONE; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFF2DE2FF.toInt())
            setPadding((22 * dp).toInt(), (12 * dp).toInt(), (22 * dp).toInt(), (12 * dp).toInt())
        }
        root.addView(engageBtn, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (90 * dp).toInt() })

        exitVr = button("Exit VR") { setVr(false) }.apply { visibility = View.GONE }
        root.addView(exitVr, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        title = buildTitleScreen()
        root.addView(title, FrameLayout.LayoutParams(-1, -1))
        fxLayer = TouchFxLayer(this)
        root.addView(fxLayer, FrameLayout.LayoutParams(-1, -1))

        // Boot sequence: full on first launch and after an update, quick otherwise, none with FX off.
        if (savedInstanceState == null && Fx.level != Fx.OFF) {
            val full = Fx.level == Fx.FULL && prefs.getInt("bootVersion", 0) != BuildConfig.VERSION_CODE
            boot = BootView(this, full, BuildConfig.VERSION_NAME) {
                boot?.let { root.removeView(it) }; boot = null
                prefs.edit().putInt("bootVersion", BuildConfig.VERSION_CODE).apply()
                sound.play(SoundEvent.WHOOSH)
            }
            root.addView(boot, FrameLayout.LayoutParams(-1, -1))
            sound.play(SoundEvent.BOOT)
        }

        setContentView(root)
        usb.register()
        handleUsbIntent(intent)
        ui.post(statusTick)
    }

    // ------------------------------------------------------------------ UI building
    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 12f; isAllCaps = false; setTextColor(Palette.text)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
        background = GradientDrawable().apply { setColor(Palette.button); cornerRadius = 8 * dp; setStroke((1 * dp).toInt(), Palette.buttonStroke) }
        setOnClickListener { sound.play(SoundEvent.BUTTON); onClick() }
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
            background = GradientDrawable().apply { setColor(Palette.button); cornerRadius = 8 * dp }
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    (v as? TextView)?.setTextColor(Palette.text)
                    val s = Scenario.values()[pos]
                    if (renderer.requestedScenario != s) {
                        renderer.requestedScenario = s
                        prefs.edit().putInt("scenario", pos).apply()
                        applyLevelPrefs(s)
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
        raceBtn = button("Race Setup") { showRaceSetup() }
        row.addView(raceBtn)
        rateBtn = button("") { cycleRate() }
        row.addView(rateBtn)
        viewBtn = button("") { toggleView() }
        row.addView(viewBtn)
        droneBtn = button("") { cycleDrone() }
        row.addView(droneBtn)
        camBtn = button("") { toggleCam360() }
        row.addView(camBtn)
        reframeBtn = button("Reframe") { startReframe() }
        row.addView(reframeBtn)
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
        updateTierButton(); updateRateButton(); updateViewButton(); updateDroneButtons()
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    /** Shown instead of the control bar while reframing a 360 flight. */
    private fun buildReframeBar(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * dp).toInt(), (5 * dp).toInt(), (6 * dp).toInt(), (5 * dp).toInt())
        }
        row.addView(TextView(this).apply {
            text = "REFRAME"; textSize = 13f; setTextColor(Palette.accent); typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding((4 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        })
        playBtn = button("❚❚ Pause") { renderer.replayPlaying = !renderer.replayPlaying }
        row.addView(playBtn)
        row.addView(button("⟲ Restart") { renderer.replayRestart = true })
        rfRecBtn = button("● REC") { reframeRecord() }
        row.addView(rfRecBtn)
        row.addView(button("Recenter") { recenterLook() })
        row.addView(viewBtnClone())
        row.addView(button("Exit Reframe") { stopReframe() })
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    private fun viewBtnClone() = button("View") { toggleView() }.also { b -> b.tag = "rfView"; b.text = viewBtn.text }

    // ------------------------------------------------------------------ drones, 360 camera, reframe
    /** Each level remembers its own view and drone. */
    private fun applyLevelPrefs(s: Scenario) {
        renderer.thirdPerson = viewPref(s)
        renderer.drone = dronePref(s)
        updateViewButton(); updateDroneButtons()
    }

    private fun dronePref(s: Scenario) = DroneKind.of(prefs.getString("drone_${s.name}", null)) ?: s.defaultDrone

    private fun cycleDrone() {
        val d = DroneKind.values()[(renderer.drone.ordinal + 1) % DroneKind.values().size]
        renderer.drone = d
        prefs.edit().putString("drone_${renderer.requestedScenario.name}", d.key).apply()
        recenterLook()
        updateDroneButtons()
        hud.message("${d.label} ready")
    }

    private fun toggleCam360() {
        renderer.cam360 = !renderer.cam360
        prefs.edit().putBoolean("cam360", renderer.cam360).apply()
        if (renderer.cam360) renderer.clearFlightLog = true   // a new 360 flight starts now
        recenterLook()
        updateDroneButtons()
        hud.message(if (renderer.cam360) "360 mode: drag to look around, pinch to zoom" else "Single Lens: normal FPV camera")
    }

    private fun updateDroneButtons() {
        droneBtn.text = "Drone: ${renderer.drone.label.removePrefix("DJI ")}"
        val a360 = renderer.drone == DroneKind.AVATA360
        camBtn.visibility = if (a360) View.VISIBLE else View.GONE
        camBtn.text = if (renderer.cam360) "Cam: 360°" else "Cam: Single Lens"
        reframeBtn.visibility = if (a360 && renderer.cam360) View.VISIBLE else View.GONE
    }

    private fun recenterLook() { renderer.lookYaw = 0f; renderer.lookPitch = 0f; renderer.fov = 75f }

    private fun startReframe() {
        if (renderer.flightSeconds < 1f) { hud.message("Fly in 360 mode first, then tap Reframe"); return }
        if (recording) renderer.recordRequest = -1
        recenterLook()
        renderer.reframe = true
        bar.visibility = View.GONE; tuner.visibility = View.GONE
        reframeBar.visibility = View.VISIBLE
        reframeBar.findViewWithTag<Button>("rfView")?.text = viewBtn.text
        hud.message("Drag to aim · pinch to zoom · tap ● REC to save this view")
        sound.play(SoundEvent.WHOOSH)
    }

    private fun stopReframe() {
        if (recording) renderer.recordRequest = -1
        renderer.reframe = false
        recenterLook()
        reframeBar.visibility = View.GONE
        bar.visibility = View.VISIBLE
        hud.reframeProgress = -1f
    }

    /** REC while reframing: at the end of the flight it starts again from the top; the clip stops itself at the end. */
    private fun reframeRecord() {
        if (!recording && !renderer.replayPlaying && renderer.replayTime >= renderer.replayDuration - 0.05f) renderer.replayRestart = true
        if (!recording) renderer.replayPlaying = true
        toggleRecording()
    }

    /** 360 mode: drag to look (or swing the camera around the drone in Behind view), pinch to zoom, double-tap to recenter. */
    private val lookTouch = object : View.OnTouchListener {
        private var lastX = 0f; private var lastY = 0f; private var pinch = 0f; private var lastUp = 0L; private var downAt = 0L
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            if (!renderer.lookActive || renderer.titleMode || renderer.vrMode) return false
            val k = Math.toRadians(renderer.fov.toDouble()).toFloat() / v.height.coerceAtLeast(1)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = e.x; lastY = e.y; downAt = System.currentTimeMillis() }
                MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) pinch = spread(e)
                MotionEvent.ACTION_MOVE -> {
                    if (e.pointerCount >= 2) {
                        val d = spread(e)
                        if (pinch > 0f && d > 0f) renderer.fov = (renderer.fov * pinch / d).coerceIn(40f, 120f)
                        pinch = d
                    } else {
                        var yaw = renderer.lookYaw - (e.x - lastX) * k
                        if (yaw > Math.PI) yaw -= (2 * Math.PI).toFloat()
                        if (yaw < -Math.PI) yaw += (2 * Math.PI).toFloat()
                        renderer.lookYaw = yaw
                        renderer.lookPitch = (renderer.lookPitch + (e.y - lastY) * k).coerceIn(-1.5f, 1.5f)
                    }
                    lastX = e.x; lastY = e.y
                }
                MotionEvent.ACTION_UP -> {
                    val now = System.currentTimeMillis()
                    if (now - downAt < 200) {
                        if (now - lastUp < 350) { recenterLook(); lastUp = 0L } else lastUp = now
                    }
                    pinch = 0f
                }
                MotionEvent.ACTION_CANCEL -> pinch = 0f
                MotionEvent.ACTION_POINTER_UP -> { pinch = 0f; val i = if (e.actionIndex == 0) 1 else 0; lastX = e.getX(i); lastY = e.getY(i) }
            }
            return true
        }
        private fun spread(e: MotionEvent) = kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    }

    private fun buildTitleScreen(): View {
        // Left: menu panel. Right: the GL view shows the spinning hologram (drag to rotate, pinch to zoom).
        val split = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val leftBox = FrameLayout(this).apply { setBackgroundColor(Palette.menuPanel); isClickable = true }
        // Optional artwork: drop app/src/main/assets/title_bg.jpg into the repo (see ART_PROMPTS.md).
        try {
            assets.open("title_bg.jpg").use { stream ->
                leftBox.addView(ImageView(this).apply {
                    setImageBitmap(BitmapFactory.decodeStream(stream)); scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.35f
                }, FrameLayout.LayoutParams(-1, -1))
            }
        } catch (_: Exception) {}
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        }
        col.addView(TextView(this).apply {
            text = "GABRIEL FPV SIM"; textSize = 28f; setTextColor(Palette.accent); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        })
        col.addView(TextView(this).apply {
            text = "Gap, chase, event and holo practice"; textSize = 13f; setTextColor(Palette.subText); gravity = Gravity.CENTER
        })
        col.addView(TextView(this).apply {
            text = "Created by Mark Dave"; textSize = 14f; setTextColor(Palette.amber); gravity = Gravity.CENTER
            setPadding(0, (4 * dp).toInt(), 0, (10 * dp).toInt())
        })
        col.addView(button("  FLY  ") { showTitle(false) }.apply {
            textSize = 18f; layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * dp).toInt() }
        })
        val items = listOf<Pair<String, () -> Unit>>(
            "Phone Controller" to { showPhoneControllerDialog() }, "Wi-Fi Co-op" to { showCoopDialog() },
            "Sound Studio" to { showSoundStudio() }, "Settings" to { showSettings() },
            "Share App (QR)" to { showShareDialog() }, "Credits" to { showCredits() },
        )
        for (pair in items.chunked(2)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((label, action) in pair) row.addView(button(label, action).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (5 * dp).toInt(); bottomMargin = (5 * dp).toInt() }
            })
            col.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        col.addView(TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME}"; textSize = 13f; setTextColor(Palette.subText); gravity = Gravity.CENTER
            setPadding(0, (8 * dp).toInt(), 0, 0)
        })
        leftBox.addView(android.widget.ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(-1, -1))
        split.addView(leftBox, LinearLayout.LayoutParams(0, -1, 42f))

        // Right: transparent touch area over the hologram, with its badge and the Neo/Avata switch.
        val right = FrameLayout(this)
        holoBadge = TextView(this).apply {
            textSize = 12f; setTextColor(Palette.accent); typeface = Typeface.MONOSPACE
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), 0)
        }
        right.addView(holoBadge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        right.addView(button("") { switchHoloDrone() }.also { b -> b.tag = "holoSwitch" },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, (12 * dp).toInt(), (12 * dp).toInt()) })
        right.addView(TextView(this).apply {
            text = "Drag to rotate · pinch to zoom"; textSize = 11f; setTextColor(Palette.subText)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins((12 * dp).toInt(), 0, 0, (18 * dp).toInt()) })
        right.setOnTouchListener(holoTouch)
        split.addView(right, LinearLayout.LayoutParams(0, -1, 58f))
        renderer.holoLeft = 0.42f
        right.post { updateHoloLabels(right) }
        return split
    }

    private fun updateHoloLabels(right: View = title) {
        val now = DroneKind.of(renderer.holoDrone) ?: DroneKind.NEO
        val next = DroneKind.DRONES[(DroneKind.DRONES.indexOf(now) + 1) % DroneKind.DRONES.size]
        holoBadge.text = "HOLO VIEW // ${now.label.uppercase()}"
        right.findViewWithTag<Button>("holoSwitch")?.text = "Show ${next.label.removePrefix("DJI ")}"
    }

    private fun switchHoloDrone() {
        val now = DroneKind.of(renderer.holoDrone) ?: DroneKind.NEO
        renderer.holoDrone = DroneKind.DRONES[(DroneKind.DRONES.indexOf(now) + 1) % DroneKind.DRONES.size].key
        prefs.edit().putString("holoDrone", renderer.holoDrone).apply()
        updateHoloLabels()
    }

    /** One finger: rotate the hologram. Two fingers: zoom. */
    private val holoTouch = object : View.OnTouchListener {
        private var lastX = 0f; private var lastY = 0f; private var pinch = 0f
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = e.x; lastY = e.y; renderer.holoDragging = true }
                MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) pinch = spread(e)
                MotionEvent.ACTION_MOVE -> {
                    if (e.pointerCount >= 2) {
                        val d = spread(e)
                        if (pinch > 0f && d > 0f) renderer.holoDist = (renderer.holoDist * pinch / d).coerceIn(4f, 12f)
                        pinch = d
                    } else {
                        renderer.holoYaw -= (e.x - lastX) * 0.01f
                        renderer.holoPitch = (renderer.holoPitch + (e.y - lastY) * 0.008f).coerceIn(-0.15f, 1.2f)
                    }
                    lastX = e.x; lastY = e.y
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { renderer.holoDragging = false; pinch = 0f }
                MotionEvent.ACTION_POINTER_UP -> { pinch = 0f; val k = if (e.actionIndex == 0) 1 else 0; lastX = e.getX(k); lastY = e.getY(k) }
            }
            return true
        }
        private fun spread(e: MotionEvent) = kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    }

    /** Settings: theme, effects level, sound volume and mute. */
    private fun showSettings() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setTextColor(Palette.text); typeface = Typeface.DEFAULT_BOLD; setPadding(0, (10 * dp).toInt(), 0, 0) }
        fun group(options: List<String>, selected: Int, onPick: (Int) -> Unit) = android.widget.RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
            options.forEachIndexed { i, o -> addView(android.widget.RadioButton(this@MainActivity).apply { text = o; id = 100 + i; setTextColor(Palette.text) }) }
            check(100 + selected)
            setOnCheckedChangeListener { _, id -> sound.play(SoundEvent.BUTTON); onPick(id - 100) }
        }
        val themeNow = when (prefs.getString("theme", "system")) { "light" -> 1; "dark" -> 2; else -> 0 }
        col.addView(label("Theme"))
        col.addView(group(listOf("Follow phone", "☀️ Light", "🌙 Dark"), themeNow) { i ->
            prefs.edit().putString("theme", listOf("system", "light", "dark")[i]).apply()
            ui.postDelayed({ recreate() }, 150)
        })
        col.addView(label("Effects"))
        col.addView(group(listOf("Full", "Lite", "Off"), when (Fx.level) { Fx.FULL -> 0; Fx.LITE -> 1; else -> 2 }) { i ->
            Fx.level = listOf(Fx.FULL, Fx.LITE, Fx.OFF)[i]; Fx.save(this)
        })
        col.addView(TextView(this).apply {
            text = "Lite: no flicker or auto-spin. Off: plain look, no start animation."; textSize = 12f; setTextColor(Palette.subText)
        })
        col.addView(label("Motion blur"))
        col.addView(group(listOf("Off", "Normal", "Strong"), Fx.motionBlur.coerceIn(0, 2)) { i ->
            Fx.motionBlur = i; Fx.save(this)
        })
        col.addView(TextView(this).apply {
            text = "Smooth streaks when you fly fast or turn, like a film camera. Off if the screen feels slow."; textSize = 12f; setTextColor(Palette.subText)
        })
        col.addView(label("Sound volume"))
        col.addView(android.widget.SeekBar(this).apply {
            max = 100; progress = (Fx.volume * 100).toInt()
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) { if (fromUser) { Fx.volume = p / 100f; Fx.save(this@MainActivity) } }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) { sound.play(SoundEvent.BUTTON) }
            })
        })
        col.addView(android.widget.CheckBox(this).apply {
            text = "Mute all sounds"; isChecked = Fx.muted; setTextColor(Palette.text)
            setOnCheckedChangeListener { _, on -> Fx.muted = on; Fx.save(this@MainActivity) }
        })
        col.addView(android.widget.CheckBox(this).apply {
            text = "Performance overlay"; isChecked = Fx.showPerf; setTextColor(Palette.text)
            setOnCheckedChangeListener { _, on -> Fx.showPerf = on; Fx.save(this@MainActivity) }
        })
        col.addView(TextView(this).apply {
            text = "Shows frame times on the screen while you fly, to find where it lags."; textSize = 12f; setTextColor(Palette.subText)
        })
        dialog().setTitle("Settings").setView(android.widget.ScrollView(this).apply { addView(col) })
            .setPositiveButton("Done", null).show()
    }

    /** Car Chase: pick the cars, how many run, and day / golden hour / night. The circuit restarts with the new setup. */
    private fun showRaceSetup() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setTextColor(Palette.text); typeface = Typeface.DEFAULT_BOLD; setPadding(0, (10 * dp).toInt(), 0, 0) }
        val names = mapOf("sportscar" to "Sports car", "every" to "Suzuki Every", "towner" to "Asia Towner", "hijet" to "Daihatsu Hijet")
        val order = listOf("sportscar", "every", "towner", "hijet")
        col.addView(label("Cars that run"))
        val boxes = order.map { key ->
            android.widget.CheckBox(this).apply { text = names[key]; isChecked = key in Scenarios.chaseCars; setTextColor(Palette.text) }.also { col.addView(it) }
        }
        var count = Scenarios.chaseCount.coerceIn(1, 8)
        val countLabel = label("Number of cars: $count")
        col.addView(countLabel)
        col.addView(android.widget.SeekBar(this).apply {
            max = 7; progress = count - 1
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) { count = p + 1; countLabel.text = "Number of cars: $count" }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) { sound.play(SoundEvent.BUTTON) }
            })
        })
        col.addView(TextView(this).apply {
            text = "More cars than you picked? The picked ones repeat in the line."; textSize = 12f; setTextColor(Palette.subText)
        })
        col.addView(label("Time of day"))
        var time = Scenarios.chaseTime
        col.addView(android.widget.RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
            ChaseTime.values().forEachIndexed { i, t -> addView(android.widget.RadioButton(this@MainActivity).apply { text = t.label; id = 200 + i; setTextColor(Palette.text) }) }
            check(200 + time.ordinal)
            setOnCheckedChangeListener { _, id -> sound.play(SoundEvent.BUTTON); time = ChaseTime.values()[id - 200] }
        })
        dialog().setTitle("Race Setup").setView(android.widget.ScrollView(this).apply { addView(col) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Start") { _, _ ->
                val chosen = order.filterIndexed { i, _ -> boxes[i].isChecked }
                if (chosen.isEmpty()) hud.message("No car picked: all four will run")
                Scenarios.chaseCars = chosen.ifEmpty { order }
                Scenarios.chaseCount = count
                Scenarios.chaseTime = time
                prefs.edit().putString("chaseCars", Scenarios.chaseCars.joinToString(",")).putInt("chaseCount", count)
                    .putInt("chaseTime", time.ordinal).apply()
                renderer.rebuildScene = true
                sound.play(SoundEvent.START)
            }.show()
    }

    private fun showTitle(show: Boolean) {
        if (show && renderer.reframe) stopReframe()
        title.visibility = if (show) View.VISIBLE else View.GONE
        renderer.titleMode = show       // the title hologram replaces the flight while the menu is open
        sound.play(SoundEvent.WHOOSH)
        if (!show) sound.play(SoundEvent.START)
    }

    /** Camera view is remembered per level; the two holo levels start behind the drone like the website. */
    private fun viewPref(s: Scenario) =
        prefs.getBoolean("view_${s.name}", s == Scenario.HOLO_GAPS || s == Scenario.HOLO_CHASE)

    private fun toggleView() {
        renderer.thirdPerson = !renderer.thirdPerson
        prefs.edit().putBoolean("view_${renderer.requestedScenario.name}", renderer.thirdPerson).apply()
        updateViewButton()
    }

    private fun updateViewButton() {
        viewBtn.text = if (renderer.thirdPerson) "View: Behind" else "View: FPV"
        if (::reframeBar.isInitialized) reframeBar.findViewWithTag<Button>("rfView")?.text = viewBtn.text
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            val i = ev.actionIndex
            fxLayer.tap(ev.getX(i), ev.getY(i))
        }
        return super.dispatchTouchEvent(ev)
    }

    // ------------------------------------------------------------------ actions
    private fun connectOtg() {
        if (usb.isConnected) { usb.close(); updateUsbButton(); hud.message("USB disconnected"); return }
        if (usb.autoConnect()) return
        val devices = usb.listDevices()
        AlertDialog.Builder(this, Palette.dialogTheme)
            .setTitle("Pick the controller")
            .setItems(devices.map { usb.describe(it) }.toTypedArray()) { _, which -> usb.connect(devices[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateUsbButton() {
        if (RemoteInput.active) {
            usbBtn.text = "Phone ✓ ${RemoteInput.hz} Hz"
            usbBtn.setTextColor(Palette.good)
            return
        }
        val active = ControllerState.usbActive
        usbBtn.text = when {
            usb.isConnected && active -> "USB ✓ ${usb.packetsPerSecond} Hz"
            usb.isConnected -> "USB open · no data"
            else -> "USB: off · Connect OTG"
        }
        usbBtn.setTextColor(if (active) Palette.good else Palette.text)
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
            Scenario.QC_CIRCLE -> {
                Scenarios.qcTime = ChaseTime.values()[(Scenarios.qcTime.ordinal + 1) % 3]
                prefs.edit().putInt("qcTime", Scenarios.qcTime.ordinal).apply()
                renderer.refreshEnv = true          // same level, new sky and light: no rebuild
            }
            else -> {}
        }
        updateTierButton()
    }

    private fun updateTierButton() {
        if (::raceBtn.isInitialized) raceBtn.visibility = if (renderer.requestedScenario == Scenario.CAR_CHASE) View.VISIBLE else View.GONE
        when (renderer.requestedScenario) {
            Scenario.GAPS -> { tierBtn.visibility = View.VISIBLE; tierBtn.text = "Gap: ${renderer.requestedTier.label}" }
            Scenario.CAR_CHASE -> { tierBtn.visibility = View.VISIBLE; tierBtn.text = if (Scenarios.carsFast) "Cars: Fast" else "Cars: Slow" }
            Scenario.QC_CIRCLE -> { tierBtn.visibility = View.VISIBLE; tierBtn.text = "Time: ${Scenarios.qcTime.label}" }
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
            hud.touchEnabled = !active && !RemoteInput.active && !renderer.reframe
            hud.creditText = if (renderer.requestedScenario == Scenario.QC_CIRCLE) "Map data © OpenStreetMap contributors" else ""
            val es = if (renderer.titleMode) 0 else renderer.engageState
            engageBtn.visibility = if (es == 0) View.GONE else View.VISIBLE
            engageBtn.text = if (es == 2) "TAKE CONTROL" else "ENGAGE"
            val d = renderer.drone
            hud.droneText = d.label.uppercase() + when {
                d != DroneKind.AVATA360 -> ""
                !renderer.cam360 -> " · SINGLE LENS"
                else -> " · 360° · %d:%02d saved".format(renderer.flightSeconds.toInt() / 60, renderer.flightSeconds.toInt() % 60)
            }
            if (renderer.reframe) {
                val t = renderer.replayTime; val total = renderer.replayDuration
                hud.reframeProgress = if (total > 0f) t / total else 0f
                hud.reframeText = "%d:%02d / %d:%02d · drag to aim · pinch to zoom · double-tap to recenter".format(
                    t.toInt() / 60, t.toInt() % 60, total.toInt() / 60, total.toInt() % 60)
                playBtn.text = if (renderer.replayPlaying) "❚❚ Pause" else "▶ Play"
            }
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
    private fun dialog() = AlertDialog.Builder(this, Palette.dialogTheme)

    private fun showCredits() {
        dialog().setTitle("Credits")
            .setMessage(
                "Gabriel FPV Sim  v${BuildConfig.VERSION_NAME}\n\n" +
                    "Created by Mark Dave\n\n" +
                    "Concept, scenarios and flight practice design: Mark Dave\n" +
                    "DJI Neo and Avata 3D scans and holo levels: GabrielFPV portfolio\n" +
                    "DJI Avata 360 model: made from DJI's published size and photos\n" +
                    "Chase cars (sports car, Asia Towner, Daihatsu Hijet): 3D files supplied by Mark Dave\n" +
                    "Suzuki Every-style van: modelled from Mark Dave's pictures\n" +
                    "Quezon City map data © OpenStreetMap contributors (ODbL), openstreetmap.org/copyright\n" +
                    "Death Star stage: Death Star, Millennium Falcon, X-wing, TIE fighter and DeLorean from 3D files supplied by Mark Dave (personal use); reactor tunnel and hall: our own design\n" +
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
            text = "Scan to download the latest Gabriel FPV Sim\n$url"; textSize = 11f; gravity = Gravity.CENTER; setTextColor(Palette.subText)
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), 0)
        })
        dialog().setTitle("Share Gabriel FPV Sim").setView(col)
            .setPositiveButton("Share link") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "Gabriel FPV Sim by Mark Dave: $url")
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
                    "2. Open Gabriel FPV Sim on the second phone → Phone Controller → This phone is the controller.\n" +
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
        applyLevelPrefs(s)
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
            val label = TextView(this).apply { setTextColor(Palette.text); textSize = 13f; width = (170 * dp).toInt() }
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
            recBtn.setTextColor(if (recording) Palette.bad else Palette.text)
            rfRecBtn.text = recBtn.text
            rfRecBtn.setTextColor(if (recording) Palette.bad else Palette.text)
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
