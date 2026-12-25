package com.markdave.fpvsim.desktop

import android.opengl.GLES30
import com.markdave.fpvsim.*
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFWImage
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import java.awt.Color
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.sin

/**
 * Gabriel FPV Sim for Windows: the phone app's levels, drones, ships, Death Star and physics in a desktop window.
 * Fly with the phone controller over Wi-Fi (same app, "Phone Controller" mode) or with the keyboard.
 * `--smoke <dir>`: test run for CI; flies a few set routes and saves screenshots, then exits.
 */
fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val i = args.indexOf("--smoke")
    App(if (i >= 0) args.getOrElse(i + 1) { "smoke" } else null).run()
}

const val APK_URL = "https://github.com/gnotesamsung7-hue/fpv-motion-sim/releases/latest/download/fpv-motion-sim.apk"

class App(private val smokeDir: String?) {
    private var window = 0L
    private var fbW = 1280; private var fbH = 720
    private var showPerf = false
    private val clock = FrameClock()            // steady frame times (period set from the monitor's refresh rate)
    private val version = App::class.java.getResource("/version.txt")?.readText()?.trim() ?: "dev"
    private lateinit var scene: Scene
    private val overlay = Overlay()
    private var inTitle = true; private var showHelp = false; private var fullscreen = false
    private var levelIdx = Scenario.DEATH_STAR.ordinal; private var craftIdx = DroneKind.AVATA.ordinal
    private var builtLevel = -1
    private val toasts = ArrayList<Triple<String, Int, Long>>()
    private val events = ConcurrentLinkedQueue<String>()
    @Volatile private var resetFromPhone = false
    private var link: RemoteControllerLink? = null
    private var lastOverlay = 0L
    private var titleT = 0f
    private var kPitch = 0f; private var kRoll = 0f
    private var fps = 0; private var fpsN = 0; private var fpsT = 0L
    private var winX = 100; private var winY = 100; private var winW = 1280; private var winH = 720

    private fun res(name: String): ByteArray =
        App::class.java.getResourceAsStream("/assets/$name")?.use { it.readBytes() } ?: throw IllegalStateException("missing $name")

    fun run() {
        if (!GLFW.glfwInit()) throw IllegalStateException("Could not start the window system")
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3); GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3)
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE); GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE)
        if (smokeDir == null) GLFW.glfwWindowHint(GLFW.GLFW_MAXIMIZED, GLFW.GLFW_TRUE)
        window = GLFW.glfwCreateWindow(winW, winH, "Gabriel FPV Sim $version", 0L, 0L)
        if (window == 0L) throw IllegalStateException("Could not open a window with OpenGL 3.3. Update your graphics driver.")
        GLFW.glfwMakeContextCurrent(window)
        GLFW.glfwSwapInterval(1)
        GLFW.glfwGetVideoMode(GLFW.glfwGetPrimaryMonitor())?.let { if (it.refreshRate() > 20) clock.period = 1f / it.refreshRate() }
        GL.createCapabilities()
        GL30.glBindVertexArray(GL30.glGenVertexArrays())      // core profile needs one bound
        setIcon()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glDisable(GLES30.GL_CULL_FACE)

        // the same files as the phone app, packed inside the app
        CityModels.load { res(it) }
        CarModels.load { String(res(it)) }
        val models = HashMap<String, DroneModel>()
        for (k in DroneKind.DRONES) try { models[k.key] = DroneModel.parse(String(res("${k.key}.json"))) } catch (_: Exception) {}
        scene = Scene(models).apply { initGl(); onToast = { s, c -> toast(s, c) } }
        overlay.initGl()
        println("Gabriel FPV Sim $version · OpenGL ${GL11.glGetString(GL11.GL_VERSION)} · ${GL11.glGetString(GL11.GL_RENDERER)}")

        if (smokeDir == null) {
            link = RemoteControllerLink(onReset = { resetFromPhone = true }, onEvent = { events.add(it) }).also { it.start() }
            GLFW.glfwShowWindow(window)
            loop()
        } else smokeTest(File(smokeDir))
        link?.stop()
        GLFW.glfwDestroyWindow(window); GLFW.glfwTerminate()
    }

    private fun setIcon() {
        try {
            val sizes = listOf(16, 32, 48, 64, 128, 256)
            val imgs = GLFWImage.malloc(sizes.size)
            sizes.forEachIndexed { i, s ->
                val im = ImageIO.read(App::class.java.getResourceAsStream("/icons/icon-$s.png"))
                val bb = ByteBuffer.allocateDirect(s * s * 4).order(ByteOrder.nativeOrder())
                for (y in 0 until s) for (x in 0 until s) { val p = im.getRGB(x, y); bb.put((p shr 16).toByte()).put((p shr 8).toByte()).put(p.toByte()).put((p ushr 24).toByte()) }
                bb.flip()
                imgs.position(i); imgs.width(s); imgs.height(s); imgs.pixels(bb)
            }
            imgs.position(0)
            GLFW.glfwSetWindowIcon(window, imgs)
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- input
    private val down = HashSet<Int>()
    private fun held(k: Int) = GLFW.glfwGetKey(window, k) == GLFW.GLFW_PRESS
    private fun tapped(k: Int): Boolean {
        val now = held(k)
        val was = k in down
        if (now) down.add(k) else down.remove(k)
        return now && !was
    }

    private fun toast(s: String, color: Int) { synchronized(toasts) { toasts.add(Triple(s, color, System.currentTimeMillis())); if (toasts.size > 4) toasts.removeAt(0) } }

    private fun ensureLevel() {
        if (builtLevel == levelIdx) return
        scene.scenario = Scenario.values()[levelIdx]
        scene.build()
        builtLevel = levelIdx
    }

    private fun loop() {
        var last = System.nanoTime()
        while (!GLFW.glfwWindowShouldClose(window)) {
            GLFW.glfwPollEvents()
            val now = System.nanoTime()
            val dt = clock.dt(((now - last) / 1e9f).coerceIn(0f, 0.05f)); FramePerf.frame(now - last, now); last = now
            val w = IntArray(1); val h = IntArray(1); GLFW.glfwGetFramebufferSize(window, w, h)
            fbW = maxOf(1, w[0]); fbH = maxOf(1, h[0])
            while (true) { val e = events.poll() ?: break; toast(e, 0x2DE2FF) }
            keys()
            ensureLevel()
            if (inTitle) {
                titleT += dt
                drawTitleBackground()
            } else {
                if (resetFromPhone) { resetFromPhone = false; scene.reset(); toast("Reset", 0x2DE2FF) }
                val t0 = System.nanoTime(); flyInput(dt); val t1 = System.nanoTime()
                scene.draw(fbW, fbH, dt)
                FramePerf.addSim(t1 - t0); FramePerf.addDraw(System.nanoTime() - t1)
            }
            if (System.currentTimeMillis() - lastOverlay > 50) { drawOverlay(); lastOverlay = System.currentTimeMillis() }
            overlay.draw(fbW, fbH)
            GLFW.glfwSwapBuffers(window)
            fpsN++; if (System.currentTimeMillis() - fpsT > 1000) { fps = fpsN; fpsN = 0; fpsT = System.currentTimeMillis(); autoResolution() }
        }
    }

    /** Keep the game smooth: draw the 3D view smaller when the fps drops, sharper again when there's room. */
    private var goodSeconds = 0
    private fun autoResolution() {
        val cap = minOf(1f, kotlin.math.sqrt(1920f * 1080f / (fbW.toFloat() * fbH)))   // never more than full HD worth of pixels
        val s = scene.renderScale
        when {
            fps < 50 && s > 0.5f -> { scene.renderScale = maxOf(0.5f, s - 0.1f); goodSeconds = 0 }
            fps >= 58 && s < cap -> { if (++goodSeconds >= 3) { scene.renderScale = minOf(cap, s + 0.05f); goodSeconds = 0 } }
            s > cap -> scene.renderScale = cap
            else -> goodSeconds = 0
        }
    }

    private fun keys() {
        if (tapped(GLFW.GLFW_KEY_F11)) toggleFullscreen()
        if (tapped(GLFW.GLFW_KEY_H)) showHelp = !showHelp
        if (tapped(GLFW.GLFW_KEY_F3)) showPerf = !showPerf
        val n = Scenario.values().size; val crafts = DroneKind.values()
        if (inTitle) {
            if (tapped(GLFW.GLFW_KEY_DOWN)) levelIdx = (levelIdx + 1) % n
            if (tapped(GLFW.GLFW_KEY_UP)) levelIdx = (levelIdx + n - 1) % n
            if (tapped(GLFW.GLFW_KEY_RIGHT)) craftIdx = (craftIdx + 1) % crafts.size
            if (tapped(GLFW.GLFW_KEY_LEFT)) craftIdx = (craftIdx + crafts.size - 1) % crafts.size
            if (tapped(GLFW.GLFW_KEY_ENTER) || tapped(GLFW.GLFW_KEY_KP_ENTER)) {
                ensureLevel(); scene.drone = crafts[craftIdx]; scene.reset(); inTitle = false; showHelp = false
            }
            if (tapped(GLFW.GLFW_KEY_ESCAPE)) GLFW.glfwSetWindowShouldClose(window, true)
            return
        }
        if (tapped(GLFW.GLFW_KEY_ESCAPE)) { inTitle = true; return }
        if (tapped(GLFW.GLFW_KEY_TAB)) {
            val back = held(GLFW.GLFW_KEY_LEFT_SHIFT) || held(GLFW.GLFW_KEY_RIGHT_SHIFT)
            levelIdx = (levelIdx + (if (back) n - 1 else 1)) % n; ensureLevel(); toast(scene.scenario.label, 0x2DE2FF)
        }
        if (tapped(GLFW.GLFW_KEY_C)) { craftIdx = (craftIdx + 1) % crafts.size; scene.drone = crafts[craftIdx]; scene.reset(); toast(scene.drone.label, 0x2DE2FF) }
        if (tapped(GLFW.GLFW_KEY_V)) scene.thirdPerson = !scene.thirdPerson
        if (tapped(GLFW.GLFW_KEY_1)) scene.rateMode = RateMode.CINE
        if (tapped(GLFW.GLFW_KEY_2)) scene.rateMode = RateMode.NORMAL
        if (tapped(GLFW.GLFW_KEY_3)) scene.rateMode = RateMode.SPORT
        if (tapped(GLFW.GLFW_KEY_B)) { scene.blurLevel = (scene.blurLevel + 1) % 3; toast("Motion blur: " + listOf("Off", "Normal", "Strong")[scene.blurLevel], 0x2DE2FF) }
        if (tapped(GLFW.GLFW_KEY_R)) scene.reset()
        if (tapped(GLFW.GLFW_KEY_E)) scene.engageRequested = true
        if (tapped(GLFW.GLFW_KEY_G) && scene.scenario == Scenario.GAPS) {
            scene.tier = GapTier.values()[(scene.tier.ordinal + 1) % 3]; builtLevel = -1; ensureLevel(); toast("Gaps: " + scene.tier.label, 0x2DE2FF)
        }
        if (tapped(GLFW.GLFW_KEY_T) && scene.scenario == Scenario.QC_CIRCLE) {
            Scenarios.qcTime = ChaseTime.values()[(Scenarios.qcTime.ordinal + 1) % 3]; scene.refreshEnv(); toast("Time: " + Scenarios.qcTime.label, 0x2DE2FF)
        }
    }

    /** Phone controller when it is connected, otherwise the keyboard. */
    private fun flyInput(dt: Float) {
        if (RemoteInput.active) {
            scene.step(dt, RemoteInput.throttle, RemoteInput.pitchDeg, RemoteInput.rollDeg, RemoteInput.joyX, RemoteInput.joyY)
            return
        }
        val thr = (if (held(GLFW.GLFW_KEY_W)) 1f else 0f) - (if (held(GLFW.GLFW_KEY_S)) 1f else 0f)
        val pT = (if (held(GLFW.GLFW_KEY_DOWN)) 40f else 0f) - (if (held(GLFW.GLFW_KEY_UP)) 40f else 0f)
        val rT = (if (held(GLFW.GLFW_KEY_RIGHT)) 30f else 0f) - (if (held(GLFW.GLFW_KEY_LEFT)) 30f else 0f)
        val a = (dt * 6f).coerceAtMost(1f)
        kPitch += (pT - kPitch) * a; kRoll += (rT - kRoll) * a
        val jx = (if (held(GLFW.GLFW_KEY_D)) 1f else 0f) - (if (held(GLFW.GLFW_KEY_A)) 1f else 0f)
        val jy = (if (held(GLFW.GLFW_KEY_SPACE)) 1f else 0f) - (if (held(GLFW.GLFW_KEY_LEFT_SHIFT)) 1f else 0f)
        scene.step(dt, thr, kPitch, kRoll, jx, jy)
    }

    private fun toggleFullscreen() {
        val mon = GLFW.glfwGetPrimaryMonitor(); val mode = GLFW.glfwGetVideoMode(mon) ?: return
        if (!fullscreen) {
            val x = IntArray(1); val y = IntArray(1); val w = IntArray(1); val h = IntArray(1)
            GLFW.glfwGetWindowPos(window, x, y); GLFW.glfwGetWindowSize(window, w, h)
            winX = x[0]; winY = y[0]; winW = w[0]; winH = h[0]
            GLFW.glfwSetWindowMonitor(window, mon, 0, 0, mode.width(), mode.height(), mode.refreshRate())
        } else GLFW.glfwSetWindowMonitor(window, 0L, winX, winY, winW, winH, 0)
        fullscreen = !fullscreen
    }

    /** Title screen background: a slow camera circling the chosen level. */
    private fun drawTitleBackground() {
        val d = scene.data ?: return
        val a = titleT * 0.08f
        if (d.scenario == Scenario.DEATH_STAR) {
            scene.step(1f / 60f, 0f, 0f, 0f, 0f, 0f)
            scene.drawFrom(fbW, fbH, 1500f * cos(a), 420f, 1500f * sin(a), 0f, 0f, 0f)
        } else {
            val s = d.spawn
            scene.step(1f / 60f, 0f, 0f, 0f, 0f, 0f)
            scene.drawFrom(fbW, fbH, s[0] + 55f * cos(a), s[1] + 22f, s[2] + 55f * sin(a), s[0], s[1] + 2f, s[2])
        }
    }

    // ---------------------------------------------------------------- HUD and title text
    private fun drawOverlay() {
        // The HUD picture is at most 1600 px wide and stretched to the window: big screens don't cost more.
        val realW = fbW; val realH = fbH; val k = minOf(1f, 1600f / fbW)
        fbW = maxOf(1, (realW * k).toInt()); fbH = maxOf(1, (realH * k).toInt())
        try {
            val g = overlay.begin(fbW, fbH)
            val sc = (fbH / 900f).coerceIn(0.7f, 2f)
            if (inTitle) titleText(g, sc) else hudText(g, sc)
            if (showHelp) helpText(g, sc)
            g.dispose()
            overlay.upload()
        } finally { fbW = realW; fbH = realH }
    }

    private fun px(v: Float, s: Float) = (v * s).toInt()

    private fun controllerLines(): List<Pair<String, Color>> {
        val ips = RemoteControllerLink.localIps().filter { !it.startsWith("169.254") }.joinToString("  ")
        return if (RemoteInput.active) listOf("PHONE CONTROLLER  ● connected  ${RemoteInput.hz} Hz" to overlay.green)
        else listOf(
            "PHONE CONTROLLER  ○ waiting" to overlay.dim,
            "On your phone: Gabriel FPV Sim → Phone Controller" to overlay.white,
            "Same Wi-Fi as this PC: $ips" to overlay.white,
            "Keyboard works now (H for keys)" to overlay.dim,
        )
    }

    private fun titleText(g: Graphics2D, s: Float) {
        val o = overlay
        // title
        g.font = o.font(px(72f, s).toFloat(), bold = true)
        for (k in 3 downTo 1) { g.color = Color(0x2D, 0xE2, 0xFF, 40); g.drawString("GABRIEL", px(60f, s) - k, px(140f, s) + k); g.drawString("FPV SIM", px(60f, s) - k, px(218f, s) + k) }
        o.text(g, "GABRIEL", px(60f, s), px(140f, s), o.cyan); o.text(g, "FPV SIM", px(60f, s), px(218f, s), o.white)
        o.text(g, "v$version · Windows · created by Mark Dave", px(64f, s), px(254f, s), o.dim, o.font(px(17f, s).toFloat()))
        // levels
        val levels = Scenario.values()
        val lx = px(60f, s); val ly = px(290f, s); val lh = px(30f, s)
        o.panel(g, lx - px(14f, s), ly - px(8f, s), px(470f, s), lh * levels.size + px(96f, s))
        o.text(g, "LEVEL   ↑ ↓", lx, ly + px(18f, s), o.cyan, o.font(px(14f, s).toFloat(), bold = true))
        g.font = o.font(px(19f, s).toFloat())
        levels.forEachIndexed { i, sc ->
            val y = ly + px(48f, s) + i * lh
            if (i == levelIdx) { g.color = Color(0x2D, 0xE2, 0xFF, 60); g.fillRoundRect(lx - px(6f, s), y - px(21f, s), px(446f, s), px(28f, s), 10, 10) }
            o.text(g, (if (i == levelIdx) "▶ " else "   ") + sc.label + (if (sc == Scenario.GAPS) "  (${scene.tier.label})" else ""), lx, y, if (i == levelIdx) o.white else o.dim)
        }
        val cy = ly + px(56f, s) + levels.size * lh
        o.text(g, "◀  ${DroneKind.values()[craftIdx].label}  ▶", lx, cy + px(6f, s), o.green, o.font(px(20f, s).toFloat(), bold = true))
        o.text(g, "ENTER  fly      ESC  quit      H  keys      F11  full screen", lx, cy + px(70f, s), o.white, o.font(px(16f, s).toFloat()))
        // QR + controller
        val q = px(190f, s)
        val qx = fbW - q - px(70f, s); val qy = px(120f, s)
        o.panel(g, qx - px(250f, s), qy - px(20f, s), q + px(290f, s), q + px(220f, s))
        g.drawImage(o.qr(APK_URL, q), qx, qy, null)
        val tx = qx - px(232f, s)
        o.text(g, "Phone app + controller", tx, qy + px(24f, s), o.cyan, o.font(px(16f, s).toFloat(), bold = true))
        listOf("Scan with your phone", "to get Gabriel FPV Sim.", "Open it, tap", "Phone Controller.").forEachIndexed { i, l ->
            o.text(g, l, tx, qy + px(54f + i * 24f, s), o.white, o.font(px(15f, s).toFloat()))
        }
        controllerLines().forEachIndexed { i, (l, c) -> o.text(g, l, qx - px(232f, s), qy + q + px(40f + i * 24f, s), c, o.font(px(15f, s).toFloat(), bold = i == 0)) }
    }

    private fun hudText(g: Graphics2D, s: Float) {
        val o = overlay; val p = scene.physics
        val f14 = o.font(px(14f, s).toFloat()); val f18b = o.font(px(18f, s).toFloat(), bold = true)
        // top left: level and settings
        o.panel(g, px(16f, s), px(16f, s), px(430f, s), px(94f, s))
        o.text(g, "GABRIEL FPV SIM  v$version", px(30f, s), px(40f, s), o.cyan, o.font(px(13f, s).toFloat(), bold = true))
        o.text(g, scene.scenario.label, px(30f, s), px(66f, s), o.white, f18b)
        o.text(g, "${scene.drone.label} · ${scene.rateMode.label} · ${if (scene.thirdPerson) "Behind" else "FPV"} · blur ${listOf("off", "normal", "strong")[scene.blurLevel]} · $fps fps · res ${(scene.renderScale * 100).toInt()}%",
            px(30f, s), px(92f, s), o.dim, f14)
        // bottom left: flight numbers
        val lines = ArrayList<Pair<String, Color>>()
        lines.add("SPEED %3.0f km/h    ALT %4.0f m".format(p.speed * 3.6f, scene.altitude()) to o.white)
        lines.add("GAPS ${scene.gaps}    STREAK ${scene.streak} (best ${scene.bestStreak})" to o.white)
        val t = scene.targetDistance()
        if (t < 99f) lines.add((if (scene.scenario == Scenario.DEATH_STAR) "SHIP" else "CAR") + " %.0f m".format(t) to o.green)
        val d = scene.data
        if (d != null && d.orbitGM > 0f && p.orbitBlend > 0.05f) lines.add(when {
            p.apoapsis < 0f -> "ORBIT: ESCAPING"
            p.periapsis < 0f -> "ORBIT: Pe below the surface · Ap %.0f m".format(p.apoapsis)
            else -> "ORBIT: Pe %.0f m · Ap %.0f m".format(p.periapsis, p.apoapsis)
        } to o.cyan)
        val bh = px(16f + 26f * lines.size, s)
        o.panel(g, px(16f, s), fbH - bh - px(16f, s), px(430f, s), bh)
        lines.forEachIndexed { i, (l, c) -> o.text(g, l, px(30f, s), fbH - bh - px(16f, s) + px(30f + 26f * i, s), c, o.font(px(17f, s).toFloat(), mono = true)) }
        if (scene.scenario == Scenario.QC_CIRCLE) o.text(g, "Map data © OpenStreetMap contributors", fbW - px(330f, s), fbH - px(14f, s), o.dim, o.font(px(13f, s).toFloat()))
        if (showPerf) {     // F3: frame times (to find where it lags)
            val pl = FramePerf.text.split('\n')
            val pw = px(560f, s); val py = fbH - bh - px(32f, s) - px(16f + 22f * pl.size, s)
            o.panel(g, px(16f, s), py, pw, px(16f + 22f * pl.size, s))
            pl.forEachIndexed { i, l -> o.text(g, l, px(30f, s), py + px(28f + 22f * i, s), o.white, o.font(px(14f, s).toFloat(), mono = true)) }
        }
        // top right: controller
        val cl = controllerLines()
        val cw = px(470f, s); val ch = px(20f + 24f * cl.size, s)
        o.panel(g, fbW - cw - px(16f, s), px(16f, s), cw, ch, if (RemoteInput.active) o.green else o.cyan)
        cl.forEachIndexed { i, (l, c) -> o.text(g, l, fbW - cw, px(40f + 24f * i, s), c, o.font(px(14f, s).toFloat(), bold = i == 0)) }
        // middle: proximity, ENGAGE, messages
        if (p.nearestObstacle < 1.0f * maxOf(1f, p.radius)) o.text(g, "PROXIMITY %.1f m".format(p.nearestObstacle), fbW / 2 - px(90f, s), px(150f, s), Color(0xFF, 0xB3, 0x47), f18b)
        when (scene.engageState) {
            1 -> centered(g, "[E]  ENGAGE  — let the drone fly into the tunnel", fbH - px(110f, s), o.cyan, s)
            2 -> centered(g, "[E]  TAKE CONTROL", fbH - px(110f, s), o.green, s)
        }
        val now = System.currentTimeMillis()
        synchronized(toasts) {
            toasts.removeAll { now - it.third > 1600 }
            toasts.forEachIndexed { i, (m, c, _) -> centered(g, m, fbH / 2 - px(60f, s) + px(34f * i, s), Color(c), s) }
        }
    }

    private fun centered(g: Graphics2D, m: String, y: Int, c: Color, s: Float) {
        g.font = overlay.font(px(22f, s).toFloat(), bold = true)
        val w = g.fontMetrics.stringWidth(m)
        overlay.panel(g, fbW / 2 - w / 2 - px(16f, s), y - px(28f, s), w + px(32f, s), px(40f, s), c)
        overlay.text(g, m, fbW / 2 - w / 2, y, c)
    }

    private fun helpText(g: Graphics2D, s: Float) {
        val keys = listOf(
            "FLY (keyboard)" to "", "W / S" to "forward / back", "↑ / ↓" to "nose down / up", "← / →" to "turn left / right",
            "A / D" to "slide left / right", "Space / Shift" to "up / down", "" to "",
            "1  2  3" to "Cine · Normal · Sport", "V" to "FPV / Behind view", "C" to "next drone or ship", "Tab / Shift+Tab" to "next / previous level",
            "G" to "gap size (Gaps)", "T" to "time of day (Quezon City)", "E" to "ENGAGE (Death Star tunnel)", "B" to "motion blur", "R" to "reset position",
            "F11" to "full screen", "Esc" to "menu", "H" to "hide this", "F3" to "frame times",
        )
        val w = px(520f, s); val h = px(40f + 26f * keys.size, s)
        val x = fbW / 2 - w / 2; val y = fbH / 2 - h / 2
        overlay.panel(g, x, y, w, h)
        keys.forEachIndexed { i, (k, v) ->
            val yy = y + px(36f + 26f * i, s)
            if (v.isEmpty()) overlay.text(g, k, x + px(24f, s), yy, overlay.cyan, overlay.font(px(16f, s).toFloat(), bold = true))
            else { overlay.text(g, k, x + px(24f, s), yy, overlay.green, overlay.font(px(16f, s).toFloat(), bold = true)); overlay.text(g, v, x + px(220f, s), yy, overlay.white, overlay.font(px(16f, s).toFloat())) }
        }
    }

    // ---------------------------------------------------------------- CI test run
    private fun smokeTest(dir: File) {
        dir.mkdirs()
        GLFW.glfwShowWindow(window)
        fun frame(fly: Boolean, n: Int, thr: Float = 0f, pitch: Float = 0f, roll: Float = 0f): Long {
            val t0 = System.nanoTime()
            repeat(n) {
                val w = IntArray(1); val h = IntArray(1); GLFW.glfwGetFramebufferSize(window, w, h); fbW = maxOf(1, w[0]); fbH = maxOf(1, h[0])
                FramePerf.verts = 0; FramePerf.draws = 0            // so a shot reports its own frame
                if (fly) { scene.step(1f / 60f, thr, pitch, roll, 0f, 0f); scene.draw(fbW, fbH, 1f / 60f) } else { titleT += 1f / 60f; drawTitleBackground() }
                drawOverlay(); overlay.draw(fbW, fbH)
                if (it < n - 1) { GLFW.glfwSwapBuffers(window); GLFW.glfwPollEvents() }
            }
            return (System.nanoTime() - t0) / n / 1000
        }
        fun shot(name: String) {
            val bb = ByteBuffer.allocateDirect(fbW * fbH * 4).order(ByteOrder.nativeOrder())
            GL11.glReadPixels(0, 0, fbW, fbH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, bb)
            val im = BufferedImage(fbW, fbH, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until fbH) for (x in 0 until fbW) {
                val i = ((fbH - 1 - y) * fbW + x) * 4
                im.setRGB(x, y, ((bb.get(i).toInt() and 255) shl 16) or ((bb.get(i + 1).toInt() and 255) shl 8) or (bb.get(i + 2).toInt() and 255))
            }
            ImageIO.write(im, "png", File(dir, "$name.png"))
            GLFW.glfwSwapBuffers(window)
            println("SHOT $name ${fbW}x$fbH, ${FramePerf.verts} vertices in ${FramePerf.draws} draws")
        }
        fun level(s: Scenario, craft: DroneKind, third: Boolean) {
            levelIdx = s.ordinal; ensureLevel(); scene.drone = craft; craftIdx = craft.ordinal; scene.thirdPerson = third; scene.reset(); inTitle = false
        }
        inTitle = true; levelIdx = Scenario.DEATH_STAR.ordinal; ensureLevel()
        println("TIME title %d us/frame".format(frame(false, 90))); shot("1_title")
        level(Scenario.GAPS, DroneKind.AVATA, false); println("TIME gaps %d us/frame".format(frame(true, 150, 0.4f))); shot("2_gaps")
        level(Scenario.CAR_CHASE, DroneKind.AVATA, true); println("TIME chase %d us/frame".format(frame(true, 180, 0.6f))); shot("3_chase")
        level(Scenario.QC_CIRCLE, DroneKind.AVATA360, true); scene.rateMode = RateMode.SPORT
        frame(true, 80, 0.6f, -25f); println("TIME qc %d us/frame".format(frame(true, 60, 0.5f, 0f))); shot("4_qc")
        scene.renderScale = 0.6f; println("TIME qc at 60%% resolution %d us/frame".format(frame(true, 60, 0.5f, 0f))); shot("4c_qc_res60"); scene.renderScale = 1f
        builtLevel = -1; level(Scenario.QC_CIRCLE, DroneKind.AVATA, false); scene.rateMode = RateMode.NORMAL
        Scenarios.qcTime = ChaseTime.NIGHT; scene.refreshEnv()          // time of day without rebuilding the level
        frame(true, 90, 0.5f, -20f); frame(true, 30, 0.4f, 5f); shot("4b_qc_night")
        scene.lodDistance = 1e9f; scene.draw(fbW, fbH, 0f); drawOverlay(); overlay.draw(fbW, fbH); shot("4d_qc_night_all_near_trees")   // far-tree check
        scene.lodDistance = WorldTiles.LOD_DIST; Scenarios.qcTime = ChaseTime.DAY; scene.refreshEnv()
        level(Scenario.DEATH_STAR, DroneKind.AVATA, false); scene.rateMode = RateMode.SPORT; scene.blurLevel = 1
        frame(true, 120, 1f, -30f); println("TIME deathstar %d us/frame".format(frame(true, 60, 1f, 0f))); shot("5_trench_fpv")
        level(Scenario.DEATH_STAR, DroneKind.XWING, true); scene.rateMode = RateMode.NORMAL
        frame(true, 100, 0.8f, -25f); frame(true, 60, 0.8f, 0f, 6f); shot("6_xwing_behind")
        showHelp = true; level(Scenario.HOLO_GAPS, DroneKind.NEO, false); frame(true, 60, 0.3f); shot("7_holo_help"); showHelp = false
        run {   // HUD redraw + upload cost (done 20 times a second while flying)
            repeat(5) { drawOverlay() }
            val t0 = System.nanoTime(); repeat(20) { drawOverlay() }
            println("TIME overlay %d us per redraw at %dx%d".format((System.nanoTime() - t0) / 20 / 1000, fbW, fbH))
        }
        println("SMOKE OK")
    }
}
