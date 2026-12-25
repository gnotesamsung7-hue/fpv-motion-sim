package com.markdave.fpvsim

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One vertex buffer of triangles. Built from 10 floats per vertex (LowPolyMeshBuilder), stored on the graphics
 * chip in 20 bytes: position (3 floats), normal (3 signed bytes), colour (3 bytes) and emit (1 byte, x60, so
 * 0.1 ... 3 stay exact). Half the memory and bandwidth of the old 40-byte layout; colours were 8-bit already.
 */
class GpuMesh(data: FloatArray, private val mode: Int = GLES30.GL_TRIANGLES) {
    val count = data.size / LowPolyMeshBuilder.FLOATS_PER_VERTEX
    private val vbo = IntArray(1)

    init {
        if (count > 0) {
            GLES30.glGenBuffers(1, vbo, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
            val bb = pack(data, count)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, count * STRIDE, bb, GLES30.GL_STATIC_DRAW)
        }
    }

    fun draw() {
        if (count == 0) return
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, STRIDE, 0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_BYTE, true, STRIDE, 12)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_UNSIGNED_BYTE, true, STRIDE, 16)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_UNSIGNED_BYTE, false, STRIDE, 19)   // shader divides by 60
        GLES30.glDrawArrays(mode, 0, count)
        FramePerf.verts += count; FramePerf.draws++
    }

    companion object {
        const val STRIDE = 20
        private var staging: ByteBuffer? = null           // one reusable upload buffer (freed after a scene is built)

        private fun pack(d: FloatArray, n: Int): ByteBuffer {
            val need = n * STRIDE
            var bb = staging
            if (bb == null || bb.capacity() < need) { bb = ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder()); staging = bb }
            bb!!.clear()
            fun sb(v: Float) = (v * 127f).roundToInt().coerceIn(-127, 127).toByte()
            fun ub(v: Float) = (v * 255f).roundToInt().coerceIn(0, 255).toByte()
            var o = 0
            for (i in 0 until n) {
                bb.putFloat(d[o]); bb.putFloat(d[o + 1]); bb.putFloat(d[o + 2])
                bb.put(sb(d[o + 3])); bb.put(sb(d[o + 4])); bb.put(sb(d[o + 5])); bb.put(0)
                bb.put(ub(d[o + 6])); bb.put(ub(d[o + 7])); bb.put(ub(d[o + 8]))
                bb.put((d[o + 9] * 60f).roundToInt().coerceIn(0, 255).toByte())
                o += LowPolyMeshBuilder.FLOATS_PER_VERTEX
            }
            bb.flip()
            return bb
        }

        /** Let the upload buffer go (call after building a scene, so its memory isn't kept). */
        fun freeStaging() { staging = null }
    }

    fun release() {
        if (count > 0) GLES30.glDeleteBuffers(1, vbo, 0)
    }
}

/** Picks an RGBA8888 + depth config that can also feed the video encoder (EGL_RECORDABLE_ANDROID). */
class RecordableConfigChooser : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        val recordable = 0x3142; val es3 = 0x40; val es2 = 4
        fun attrs(renderable: Int, msaa: Boolean, rec: Boolean): IntArray {
            val a = arrayListOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_RENDERABLE_TYPE, renderable,
            )
            if (msaa) a.addAll(listOf(EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, 4))
            if (rec) a.addAll(listOf(recordable, 1))
            a.add(EGL10.EGL_NONE)
            return a.toIntArray()
        }
        val tries = listOf(
            attrs(es3, true, true), attrs(es3, false, true), attrs(es2, false, true),
            attrs(es3, false, false), attrs(es2, false, false),
        )
        for (t in tries) {
            val configs = arrayOfNulls<EGLConfig>(1); val num = IntArray(1)
            if (egl.eglChooseConfig(display, t, configs, 1, num) && num[0] > 0 && configs[0] != null) return configs[0]!!
        }
        throw IllegalStateException("No usable EGL config")
    }
}

class FpvGlRenderer(private val context: Context, private val listener: Listener) : GLSurfaceView.Renderer, FlightEvents {

    interface Listener {
        fun onSceneReady(s: Scenario)
        fun onGapCleared(label: String)
        fun onGapMissed(label: String)
        fun onClip()
        fun onRecordingChanged(recording: Boolean, message: String?)
    }

    val physics = FpvPhysicsEngine()
    @Volatile var requestedScenario = Scenario.GAPS
    @Volatile var requestedTier = GapTier.MEDIUM
    @Volatile var rateMode = RateMode.NORMAL
    @Volatile var vrMode = false
    @Volatile var resetRequested = false
    @Volatile var recordRequest = 0          // 1 = start, -1 = stop
    @Volatile var coop: CoopLink? = null
    @Volatile var sceneTime = 0f
    @Volatile var thirdPerson = false       // camera behind the scanned drone instead of FPV
    @Volatile var titleMode = true          // title screen: draw only the spinning hologram
    @Volatile var holoYaw = 0.75f           // title hologram orbit, changed by drag / pinch
    @Volatile var holoPitch = 0.3f
    @Volatile var holoDist = 7.4f
    @Volatile var holoDragging = false
    @Volatile var holoDrone = "neo"
    @Volatile var holoLeft = 0.42f          // the hologram uses the screen right of this fraction (menu sits left)
    @Volatile var drone = DroneKind.AVATA   // the drone you fly (picked per level)

    // Avata 360 camera: 360 mode lets you look anywhere (drag) and zoom (pinch); Single Lens = normal FPV.
    @Volatile var cam360 = true
    @Volatile var lookYaw = 0f              // radians, view turned right of the drone's heading
    @Volatile var lookPitch = 0f            // radians, view tilted up
    @Volatile var fov = 75f                 // degrees, 360 mode only
    val lookActive get() = drone == DroneKind.AVATA360 && cam360

    // Reframe: replay the last 360 flight and choose the view (and record it).
    @Volatile var reframe = false
    @Volatile var replayPlaying = true
    @Volatile var replayRestart = false
    @Volatile var replayTime = 0f; private set
    @Volatile var replayDuration = 0f; private set
    @Volatile var flightSeconds = 0f; private set   // length of the 360 flight saved so far
    @Volatile var clearFlightLog = false
    private val flightLog = FlightLog()
    private var wasReframe = false
    private var liveSceneTime = 0f
    private val rp = FloatArray(7)

    // The pose being shown this frame: the live flight, or the replay.
    private var poseX = 0f; private var poseY = 0f; private var poseZ = 0f
    private var poseYaw = 0f; private var posePitch = 0f; private var poseRoll = 0f; private var poseSpeed = 0f
    private var gimbalDeg = 0f              // 0 = lenses up/down (360), -90 = one lens forward (Single Lens)

    // Neo + Avata scans from the GabrielFPV portfolio and the Avata 360 model, parsed off the GL thread, uploaded when first needed.
    @Volatile private var models: Map<String, DroneModel> = emptyMap()
    private class DroneGpu(
        val body: GpuMesh, val edges: GpuMesh, val props: List<Pair<DroneModel.Prop, Array<GpuMesh>>>,
        val gimbal: Pair<DroneModel.Prop, Array<GpuMesh>>?,
    )
    private val droneGpu = HashMap<String, DroneGpu>()
    private var propAngle = 0f
    private var titleTime = 0f
    private var titleCone: GpuMesh? = null
    private var titleRings: GpuMesh? = null
    private var shadowRing: GpuMesh? = null
    private val camPos = FloatArray(3)
    private var camInit = false

    init {
        Thread {
            CityModels.load { n -> context.assets.open(n).readBytes() }
            CarModels.load { n -> context.assets.open(n).bufferedReader().readText() }   // city and chase cars first: levels wait for them
            val out = HashMap<String, DroneModel>()
            for (n in DroneKind.values().map { it.key }) {
                try { out[n] = DroneModel.parse(context.assets.open("$n.json").bufferedReader().readText()) } catch (_: Exception) {}
            }
            models = out
        }.start()
    }

    private var scene: SceneData? = null
    private var builtScenario: Scenario? = null
    private var builtTier: GapTier? = null
    private var solidMesh: GpuMesh? = null
    private var glowMesh: GpuMesh? = null
    private var skyMesh: GpuMesh? = null
    private var peerMesh: GpuMesh? = null
    private val dynMeshes = ArrayList<GpuMesh>()
    private val dynLines = ArrayList<GpuMesh?>()      // glowing outlines of moving objects (holo cars)

    private var program = 0
    private var uMvp = 0; private var uModel = 0; private var uSunDir = 0; private var uSunCol = 0; private var uAmb = 0
    private var uFogCol = 0; private var uFogDen = 0; private var uCam = 0; private var uAlpha = 0; private var uTint = 0; private var uNight = 0
    private var holoProgram = 0
    private var hMvp = 0; private var hModel = 0; private var hCam = 0; private var hCol = 0; private var hTime = 0; private var hScan = 0; private var hLight = 0

    private val proj = FloatArray(16); private val view = FloatArray(16); private val vp = FloatArray(16)
    private val model = FloatArray(16); private val mvp = FloatArray(16)
    private var viewW = 1; private var viewH = 1
    private var lastNs = 0L
    private var fpsCount = 0; private var fpsStart = 0L
    private val recorder = FlightRecorder(context)
    private val screenBlur = MotionBlur()     // camera motion blur for the screen and for recorded video
    private val recBlur = MotionBlur()

    // ---------------------------------------------------------------- shaders
    private val vs = """#version 300 es
        layout(location=0) in vec3 aPos;
        layout(location=1) in vec3 aNor;
        layout(location=2) in vec3 aCol;
        layout(location=3) in float aEmit;
        uniform mat4 uMVP;
        uniform mat4 uModel;
        out vec3 vNor; out vec3 vCol; out float vEmit; out vec3 vWorld;
        void main() {
            vec4 w = uModel * vec4(aPos, 1.0);
            vWorld = w.xyz;
            vNor = mat3(uModel) * aNor;
            vCol = aCol; vEmit = aEmit / 60.0;   // emit is stored as a byte x60 (GpuMesh)
            gl_Position = uMVP * vec4(aPos, 1.0);
        }"""

    private val fs = """#version 300 es
        precision mediump float;
        in vec3 vNor; in vec3 vCol; in float vEmit; in highp vec3 vWorld;
        uniform vec3 uSunDir; uniform vec3 uSunCol; uniform vec3 uAmb;
        uniform vec3 uFogCol; uniform float uFogDen; uniform highp vec3 uCam; uniform float uAlpha; uniform vec3 uTint;
        uniform float uNight;
        out vec4 outColor;
        void main() {
            vec3 n = normalize(vNor);
            if (!gl_FrontFacing) n = -n;
            vec3 base = vCol; float emit = vEmit; vec3 glow = vec3(0.0);
            if (vEmit > 2.5) emit = uNight;          // night lights (emit 3): lanterns, fairy lights, glow after dark
            else if (vEmit > 1.5) {
                // Building wall (emit 2 from osm_city.py): windows floor by floor (3.2 m), 2.8 m apart, from world position
                emit = 0.0;
                if (abs(n.y) < 0.4) {
                    highp vec2 cell = vec2(dot(vWorld.xz, normalize(vec2(-n.z, n.x))) / 2.8, vWorld.y / 3.2);
                    highp vec2 id = floor(cell);
                    vec2 q = fract(cell);
                    float win = id.y < 1.0
                        ? step(0.08, q.x) * step(q.x, 0.92) * step(0.12, q.y) * step(q.y, 0.75)     // shop fronts
                        : step(0.2, q.x) * step(q.x, 0.8) * step(0.28, q.y) * step(q.y, 0.82);
                    float aa = clamp(1.6 - 2.0 * max(fwidth(cell.x), fwidth(cell.y)), 0.0, 1.0);   // far away: blend to the average
                    win = mix(0.33, win, aa);
                    highp float h = fract(sin(dot(id, vec2(12.9898, 78.233))) * 43758.5453);
                    float facing = 1.0 - abs(dot(n, normalize(uCam - vWorld)));
                    vec3 glass = mix(vec3(0.13, 0.19, 0.27), uFogCol, 0.2 + 0.55 * facing * facing);
                    base = mix(vCol, glass * (0.85 + 0.3 * h), win);
                    glow = vec3(1.0, 0.76, 0.45) * win * step(0.55, h) * uNight;
                }
            }
            float d = max(dot(n, normalize(uSunDir)), 0.0);
            float hemi = 0.55 + 0.45 * n.y;
            vec3 lit = base * (uAmb * hemi * 0.8 + uSunCol * d * 0.75);
            vec3 c = mix(lit, base, emit) + glow;
            float dist = length(vWorld - uCam);
            float f = 1.0 - exp(-uFogDen * dist);
            f *= (1.0 - 0.6 * min(emit + glow.r, 1.0));
            c = mix(c, uFogCol, clamp(f, 0.0, 1.0));
            outColor = vec4(c * uTint, uAlpha);
        }"""

    // Hologram skin (same idea as the portfolio's holoSkin): bright at grazing angles, faint face-on, soft moving scanlines.
    private val holoFs = """#version 300 es
        precision mediump float;
        in vec3 vNor; in vec3 vCol; in float vEmit; in vec3 vWorld;
        uniform vec3 uCam; uniform vec3 uHoloCol; uniform float uTime; uniform float uScan; uniform float uLight;
        out vec4 outColor;
        void main() {
            vec3 n = normalize(vNor);
            vec3 v = normalize(uCam - vWorld);
            float f = pow(1.0 - abs(dot(n, v)), 2.0);
            float scan = 1.0 - uScan * 0.22 * (0.5 + 0.5 * sin(gl_FragCoord.y * 0.9 - uTime * 2.5));
            float a = (0.05 + 0.75 * f) * scan;
            if (uLight > 0.5) outColor = vec4(uHoloCol, clamp(a * 1.3, 0.0, 1.0));
            else outColor = vec4(uHoloCol * a, 1.0);
        }"""

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Shader error: " + GLES30.glGetShaderInfoLog(s))
        return s
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(program, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(program)
        uMvp = GLES30.glGetUniformLocation(program, "uMVP")
        uModel = GLES30.glGetUniformLocation(program, "uModel")
        uSunDir = GLES30.glGetUniformLocation(program, "uSunDir")
        uSunCol = GLES30.glGetUniformLocation(program, "uSunCol")
        uAmb = GLES30.glGetUniformLocation(program, "uAmb")
        uFogCol = GLES30.glGetUniformLocation(program, "uFogCol")
        uFogDen = GLES30.glGetUniformLocation(program, "uFogDen")
        uNight = GLES30.glGetUniformLocation(program, "uNight")
        uCam = GLES30.glGetUniformLocation(program, "uCam")
        uAlpha = GLES30.glGetUniformLocation(program, "uAlpha")
        uTint = GLES30.glGetUniformLocation(program, "uTint")
        holoProgram = GLES30.glCreateProgram()
        GLES30.glAttachShader(holoProgram, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(holoProgram, compile(GLES30.GL_FRAGMENT_SHADER, holoFs))
        GLES30.glLinkProgram(holoProgram)
        hMvp = GLES30.glGetUniformLocation(holoProgram, "uMVP")
        hModel = GLES30.glGetUniformLocation(holoProgram, "uModel")
        hCam = GLES30.glGetUniformLocation(holoProgram, "uCam")
        hCol = GLES30.glGetUniformLocation(holoProgram, "uHoloCol")
        hTime = GLES30.glGetUniformLocation(holoProgram, "uTime")
        hScan = GLES30.glGetUniformLocation(holoProgram, "uScan")
        hLight = GLES30.glGetUniformLocation(holoProgram, "uLight")
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        // The GL context is new: any old buffers are gone, so rebuild everything.
        builtScenario = null; solidMesh = null; glowMesh = null; skyMesh = null; dynMeshes.clear(); dynLines.clear()
        peerMesh = GpuMesh(LowPolyMeshBuilder().apply { droneModel(0xFF8A20) }.toArray())
        droneGpu.clear(); shipGpu.clear()
        titleCone = GpuMesh(buildTitleCone())
        titleRings = GpuMesh(LowPolyMeshBuilder().apply {
            flatRing(0.395f, 0.42f, 0xFFFFFF, -1.7f); flatRing(1.12f, 1.15f, 0x8C8C8C, -1.7f); flatRing(1.87f, 1.9f, 0x4D4D4D, -1.7f)
        }.toArray())
        shadowRing = GpuMesh(LowPolyMeshBuilder().apply { flatRing(0.22f, 0.29f, 0x3DFFB0) }.toArray())
        screenBlur.reset(); recBlur.reset()
        lastNs = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width; viewH = height
    }

    // ---------------------------------------------------------------- scene management
    @Volatile var rebuildScene = false      // set after the Car Chase race setup changes
    @Volatile var refreshEnv = false        // Quezon City time of day changed: new sky and light, same level (no rebuild)
    private var lastOState = -1; private var lastOSpd = 0f; private var lastOAp = 0f; private var lastOPe = 0f

    private fun ensureScene() {
        val s = requestedScenario; val t = requestedTier
        val cur = scene
        if (refreshEnv && !rebuildScene && cur != null && builtScenario == s && s == Scenario.QC_CIRCLE) {
            refreshEnv = false
            cur.env = Scenarios.qcEnv()
            skyMesh?.release(); skyMesh = GpuMesh(buildSky(cur.env)); GpuMesh.freeStaging()
            return
        }
        refreshEnv = false
        if (!rebuildScene && builtScenario == s && (s != Scenario.GAPS || builtTier == t)) return
        rebuildScene = false
        if (!CarModels.tried) return      // the chase cars are still loading (a moment after start)
        val data = Scenarios.build(s, t)
        solidMesh?.release(); glowMesh?.release(); skyMesh?.release()
        dynMeshes.forEach { it.release() }; dynMeshes.clear()
        dynLines.forEach { it?.release() }; dynLines.clear()
        solidMesh = GpuMesh(data.solid)
        data.solid = FloatArray(0)          // on the graphics chip now; a lost GL context rebuilds the level anyway
        screenBlur.forget(); recBlur.forget()
        glowMesh = GpuMesh(data.glow)
        skyMesh = GpuMesh(buildSky(data.env))
        data.dynamics.forEach { d ->
            dynMeshes.add(GpuMesh(d.mesh))
            dynLines.add(d.lines?.let { GpuMesh(it, GLES30.GL_LINES) })
        }
        GpuMesh.freeStaging()
        scene = data
        builtScenario = s; builtTier = t
        sceneTime = 0f
        flightLog.clear(); flightSeconds = 0f
        physics.ceiling = data.ceiling; physics.shell = data.shell; physics.upAt = data.upAt; setOrbit(data)
        auto = null
        physics.reset(data.spawn[0], data.spawn[1], data.spawn[2], data.spawn[3])
        Telemetry.streak = 0
        listener.onSceneReady(s)
    }

    private fun buildSky(env: SceneEnv): FloatArray {
        val b = LowPolyMeshBuilder()
        val seg = 12; val rings = 8
        fun lerp(a: Int, c: Int, f: Float): Int {
            val r = ((a shr 16 and 255) + ((c shr 16 and 255) - (a shr 16 and 255)) * f).toInt()
            val g = ((a shr 8 and 255) + ((c shr 8 and 255) - (a shr 8 and 255)) * f).toInt()
            val bl = ((a and 255) + ((c and 255) - (a and 255)) * f).toInt()
            return (r shl 16) or (g shl 8) or bl
        }
        for (j in 0 until rings) {
            val t0 = PIf * j / rings; val t1 = PIf * (j + 1) / rings
            val elev = cos((t0 + t1) / 2)
            val col = if (elev > 0) lerp(env.skyHorizon, env.skyTop, Math.pow(elev.toDouble(), 0.6).toFloat()) else env.fog
            for (i in 0 until seg) {
                val p0 = 2 * PIf * i / seg; val p1 = 2 * PIf * (i + 1) / seg
                fun x(t: Float, p: Float) = sin(t) * cos(p)
                fun z(t: Float, p: Float) = sin(t) * sin(p)
                b.quad(x(t0, p0), cos(t0), z(t0, p0), x(t0, p1), cos(t0), z(t0, p1),
                    x(t1, p1), cos(t1), z(t1, p1), x(t1, p0), cos(t1), z(t1, p0), col, 1f)
            }
        }
        return b.toArray()
    }

    // ---------------------------------------------------------------- flight events (GL thread)
    override fun onGapCleared(label: String) {
        Telemetry.gapsCleared++
        Telemetry.streak++
        if (Telemetry.streak > Telemetry.bestStreak) Telemetry.bestStreak = Telemetry.streak
        listener.onGapCleared(label)
    }

    override fun onGapMissed(label: String) {
        Telemetry.streak = 0
        listener.onGapMissed(label)
    }

    override fun onClip() {
        Telemetry.streak = 0
        listener.onClip()
    }

    // ---------------------------------------------------------------- frame
    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        if (lastNs != 0L) FramePerf.frame(now - lastNs, now)
        lastNs = now
        fpsCount++
        if (now - fpsStart > 1_000_000_000L) { Telemetry.fps = fpsCount; fpsCount = 0; fpsStart = now }

        ensureScene()
        handleRecordRequest()
        propAngle += dt * (if (titleMode) (if (Fx.level == Fx.FULL) 14f else 0f) else 28f)
        val gTarget = if (cam360) 0f else -90f      // the gimbal twists at about 180°/s, like the real one switching modes
        if (titleMode) { drawTitle(dt); return }
        val sc = scene ?: return
        gimbalDeg += (gTarget - gimbalDeg).coerceIn(-180f * dt, 180f * dt)

        if (clearFlightLog) { clearFlightLog = false; flightLog.clear(); flightSeconds = 0f }
        val replay = reframe
        if (replay != wasReframe) {
            wasReframe = replay
            if (replay) {
                liveSceneTime = sceneTime; replayTime = 0f; replayPlaying = true
                replayDuration = flightLog.duration
                if (recorder.isRecording) listener.onRecordingChanged(false, recorder.stop())
            } else {
                sceneTime = liveSceneTime
                if (recorder.isRecording) listener.onRecordingChanged(false, recorder.stop())
            }
        }
        if (replay) { drawReplay(sc, dt); return }

        val link = coop
        val simStart = System.nanoTime()
        sceneTime = if (link != null && link.followHostClock()) link.hostSceneTime() else sceneTime + dt
        sc.dynamics.forEach { it.update(sceneTime) }

        if (resetRequested) {
            resetRequested = false
            screenBlur.forget(); recBlur.forget()
            auto = null
            physics.reset(sc.spawn[0], sc.spawn[1], sc.spawn[2], sc.spawn[3])
            sc.gaps.forEach { it.inside = false }
            flightLog.clear(); flightSeconds = 0f
        }

        physics.mode = rateMode
        if (physics.kind != drone) { physics.kind = drone; flightLog.clear(); flightSeconds = 0f }
        val phone = RemoteInput.active
        val usb = !phone && ControllerState.usbActive
        val thr = if (phone) RemoteInput.throttle else if (usb) ControllerState.throttle else TouchInput.throttle
        physics.ceiling = sc.ceiling; physics.shell = sc.shell; physics.upAt = sc.upAt; setOrbit(sc)
        if (!autoStep(sc, dt)) physics.step(
            dt, thr,
            if (phone) RemoteInput.pitchDeg else if (usb) ControllerState.pitchDeg else TouchInput.pitchDeg,
            if (phone) RemoteInput.rollDeg else if (usb) ControllerState.rollDeg else TouchInput.rollDeg,
            if (phone) RemoteInput.joyX else if (usb) ControllerState.joyX else TouchInput.joyX,
            if (phone) RemoteInput.joyY else if (usb) ControllerState.joyY else TouchInput.joyY,
            sc.colliders, sc.gaps, this, sc.floorY,
        )
        Telemetry.throttlePct = thr * 100f
        Telemetry.proximityM = physics.nearestObstacle
        poseX = physics.x; poseY = physics.y; poseZ = physics.z
        poseYaw = physics.yaw; posePitch = physics.camPitch; poseRoll = physics.camRoll; poseSpeed = physics.speed
        if (lookActive) {
            flightLog.add(dt, poseX, poseY, poseZ, poseYaw, posePitch, sceneTime)
            flightSeconds = flightLog.duration
        }
        var best = 99f
        for (t in sc.targets) {
            val p = t.pose
            val dx = physics.x - p.x; val dy = physics.y - (p.y + 0.7f); val dz = physics.z - p.z
            best = min(best, sqrt(dx * dx + dy * dy + dz * dz))
        }
        Telemetry.targetM = best
        // orbit line: only re-written when a shown number changes (it was formatted every frame)
        val oState = when { sc.orbitGM <= 0f || physics.orbitBlend < 0.05f -> 0; physics.apoapsis < 0f -> 1; physics.periapsis < 0f -> 2; else -> 3 }
        val oSpd = floor(physics.speed * 3.6f + 0.5f); val oAp = floor(physics.apoapsis + 0.5f); val oPe = floor(physics.periapsis + 0.5f)
        if (oState != lastOState || oSpd != lastOSpd || (oState >= 2 && oAp != lastOAp) || (oState == 3 && oPe != lastOPe)) {
            lastOState = oState; lastOSpd = oSpd; lastOAp = oAp; lastOPe = oPe
            Telemetry.orbitText = when (oState) {
                0 -> ""
                1 -> "ORBIT: ESCAPING · %.0f km/h".format(physics.speed * 3.6f)
                2 -> "ORBIT: Pe below the surface · Ap %.0f m · %.0f km/h".format(physics.apoapsis, physics.speed * 3.6f)
                else -> "ORBIT: Pe %.0f m · Ap %.0f m · %.0f km/h".format(physics.periapsis, physics.apoapsis, physics.speed * 3.6f)
            }
        }

        link?.publishLocal(physics.x, physics.y, physics.z, physics.yaw, sceneTime, sc.scenario.ordinal, requestedTier.ordinal)
        FramePerf.addSim(System.nanoTime() - simStart)

        val drawStart = System.nanoTime()
        drawFlight(sc, dt)
        FramePerf.addDraw(System.nanoTime() - drawStart)
    }

    /** Replay of the saved 360 flight: the drone flies its path again while you choose where to look. */
    private fun drawReplay(sc: SceneData, dt: Float) {
        if (replayRestart) { replayRestart = false; replayTime = 0f; replayPlaying = true }
        replayDuration = flightLog.duration
        if (flightLog.count == 0) return
        if (replayPlaying) {
            replayTime = min(replayTime + dt, replayDuration)
            if (replayTime >= replayDuration) {
                replayPlaying = false
                if (recorder.isRecording) listener.onRecordingChanged(false, recorder.stop())   // the clip ends with the flight
            }
        }
        flightLog.sample(replayTime, rp)
        poseX = rp[0]; poseY = rp[1]; poseZ = rp[2]; poseYaw = rp[3]; posePitch = rp[4]; poseRoll = 0f; poseSpeed = rp[6]
        sceneTime = rp[5]
        sc.dynamics.forEach { it.update(sceneTime) }
        Telemetry.throttlePct = 0f
        Telemetry.proximityM = 99f
        Telemetry.targetM = 99f
        drawFlight(sc, if (replayPlaying) dt else 0f)
    }

    private val fwd = FloatArray(3)
    // scratch vectors reused every frame (no garbage while flying)
    private val scRv = FloatArray(3); private val scR = FloatArray(3); private val scR2 = FloatArray(3)
    private val scH = FloatArray(3); private val scDf = FloatArray(3)

    private fun setOrbit(sc: SceneData) {
        physics.orbitGM = sc.orbitGM; physics.orbitR0 = 560f; physics.orbitR1 = 600f; physics.orbitSurface = 500f
    }

    // ---------------------------------------------------------------- ENGAGE autopilot (Death Star tunnel)
    @Volatile var engageRequested = false     // ENGAGE / TAKE CONTROL tapped
    @Volatile var engageState = 0             // 0 nothing, 1 near the tunnel (ENGAGE shown), 2 flying itself
    private var auto: AutoPilot? = null
    private var autoDist = 0f; private var autoSpeed = 0f; private var autoSlow = false
    private val autoOut = FloatArray(6)

    private fun wrapPi(a: Float): Float { var v = a; while (v > PIf) v -= 2 * PIf; while (v < -PIf) v += 2 * PIf; return v }

    /** Runs the autopilot for this frame; true = it moved the drone (skip normal flight). */
    private fun autoStep(sc: SceneData, dt: Float): Boolean {
        val e = sc.engage
        if (e == null || reframe) { auto = null; engageState = 0; engageRequested = false; return false }
        if (auto == null) {
            val dx = physics.x - e.x; val dy = physics.y - e.y; val dz = physics.z - e.z
            val near = physics.x > e.outsideX && dx * dx + dy * dy + dz * dz < e.radius * e.radius &&
                physics.radius <= 3.5f      // the Falcon and the X-wing are too big for the 8 m windows
            engageState = if (near) 1 else 0
            if (!engageRequested) return false
            engageRequested = false
            if (!near) return false
            val pts = ArrayList<FloatArray>()
            pts.add(floatArrayOf(physics.x, physics.y, physics.z))
            val f = FloatArray(3); physics.forward(f)
            val t = e.path[0]
            if (f[0] * (t[0] - physics.x) + f[1] * (t[1] - physics.y) + f[2] * (t[2] - physics.z) > 0f)
                pts.add(floatArrayOf(physics.x + f[0] * 12f, physics.y + f[1] * 12f, physics.z + f[2] * 12f))   // keep your momentum
            if (e.needsApproach(physics.x, physics.y, physics.z)) pts.add(e.approach)
            pts.addAll(e.path)
            auto = AutoPilot(pts); autoDist = 0f; autoSpeed = max(physics.speed, 5f); autoSlow = false
        } else if (engageRequested) {
            engageRequested = false
            auto = null; engageState = 0          // TAKE CONTROL: keep the speed and direction you had
            sc.gaps.forEach { it.inside = false }
            return false
        }
        val ap = auto ?: return false
        engageState = 2
        if (autoOut[0] < e.slowX && autoDist > 0f) autoSlow = true
        val target = if (autoSlow) e.slow else e.fast
        autoSpeed += (target - autoSpeed).coerceIn(-6f * dt, 6f * dt)
        autoDist += autoSpeed * dt
        ap.at(autoDist, autoOut)
        val yaw = physics.yaw + wrapPi(AutoPilot.yawOf(autoOut[3], autoOut[5]) - physics.yaw)
        val turn = if (dt > 0f) (yaw - physics.yaw) / dt else 0f
        val roll = physics.camRoll + ((turn * 0.35f).coerceIn(-0.6f, 0.6f) - physics.camRoll) * min(1f, dt * 4f)
        val done = autoDist >= ap.length
        val v = if (done) 0f else autoSpeed
        physics.follow(autoOut[0], autoOut[1], autoOut[2], autoOut[3], autoOut[4], autoOut[5],
            if (done || sc.upAt != null) 0f else roll, v)
        if (done) { auto = null; engageState = 0; sc.gaps.forEach { it.inside = false } }
        return true
    }

    /** Camera for this frame's pose (FPV, 360 look-around, or behind), then the 3D view, VR halves and recording. */
    private fun drawFlight(sc: SceneData, dt: Float) {
        val look = lookActive
        Telemetry.speedKmh = poseSpeed * 3.6f
        Telemetry.altitudeM = poseY
        // Camera vectors. 360 mode: the view can turn anywhere and the horizon stays level (like a 360 camera).
        val camYaw = poseYaw + (if (look) lookYaw else 0f)
        val camPitch = if (look) (posePitch + lookPitch).coerceIn(-1.5f, 1.5f) else posePitch
        val camRoll = if (look) 0f else poseRoll
        Telemetry.pitchDeg = Math.toDegrees(camPitch.toDouble()).toFloat()
        Telemetry.rollDeg = Math.toDegrees(camRoll.toDouble()).toFloat()
        val f = fwd
        val cp = cos(camPitch)
        f[0] = sin(camYaw) * cp; f[1] = sin(camPitch); f[2] = -cos(camYaw) * cp
        val rx = cos(camYaw); val rz = sin(camYaw)
        val ux0 = 0f * f[2] - rz * f[1]; val uy0 = rz * f[0] - rx * f[2]; val uz0 = rx * f[1] - 0f * f[0]
        val cr = cos(camRoll); val sr = sin(camRoll)
        var ux = ux0 * cr + rx * sr; var uy = uy0 * cr; var uz = uz0 * cr + rz * sr
        // Camera: FPV from the drone, or a smooth chase camera behind and above it (3rd person).
        var ex = poseX; var ey = poseY; var ez = poseZ
        val third = thirdPerson
        val k = if (drone.isShip) drone.size * 1.43f else 1f      // the chase camera backs off for a big ship
        val rv = scRv; rv[0] = rx; rv[1] = 0f; rv[2] = rz            // camera right (VR eyes)
        if (sc.upAt != null && !reframe) {
            // Station mode (Death Star): the horizon follows the station, so the trench floor stays below you.
            val U = physics.up; val H = physics.head; val R = scR; physics.right(R)
            val ly = if (look) lookYaw else 0f
            val cy = cos(ly); val sy = sin(ly)
            val h = scH; val r = scR2
            for (i in 0..2) { h[i] = H[i] * cy + R[i] * sy; r[i] = R[i] * cy - H[i] * sy }
            val cp2 = cos(camPitch); val sp2 = sin(camPitch)
            for (i in 0..2) f[i] = h[i] * cp2 + U[i] * sp2
            ux = (U[0] * cp2 - h[0] * sp2) * cr + r[0] * sr
            uy = (U[1] * cp2 - h[1] * sp2) * cr + r[1] * sr
            uz = (U[2] * cp2 - h[2] * sp2) * cr + r[2] * sr
            rv[0] = r[0]; rv[1] = r[1]; rv[2] = r[2]
            if (third) {
                val lift = if (look) lookPitch.coerceIn(-0.6f, 1.2f) else 0f
                val back = 1.05f * k * cos(lift); val upOff = (0.38f + 1.05f * sin(lift)) * k
                val wx = poseX - h[0] * back + U[0] * upOff; val wy = poseY - h[1] * back + U[1] * upOff; val wz = poseZ - h[2] * back + U[2] * upOff
                if (!camInit) { camPos[0] = wx; camPos[1] = wy; camPos[2] = wz; camInit = true }
                val kk = if (dt <= 0f) 1f else 1f - exp(-dt * 7f)
                camPos[0] += (wx - camPos[0]) * kk; camPos[1] += (wy - camPos[1]) * kk; camPos[2] += (wz - camPos[2]) * kk
                ex = camPos[0]; ey = camPos[1]; ez = camPos[2]
                val df = scDf; physics.forward(df)
                val ahead = (if (look) 0.3f else 1.6f) * k
                val tx = poseX + df[0] * ahead + U[0] * 0.05f * k - ex; val ty = poseY + df[1] * ahead + U[1] * 0.05f * k - ey
                val tz = poseZ + df[2] * ahead + U[2] * 0.05f * k - ez
                val l = sqrt(tx * tx + ty * ty + tz * tz).coerceAtLeast(1e-4f)
                f[0] = tx / l; f[1] = ty / l; f[2] = tz / l
                ux = U[0]; uy = U[1]; uz = U[2]
            } else camInit = false
        } else if (third) {
            // In 360 mode, dragging swings the chase camera around the drone.
            val orbit = poseYaw + (if (look) lookYaw else 0f)
            val lift = if (look) lookPitch.coerceIn(-0.6f, 1.2f) else 0f
            val fhx = sin(orbit); val fhz = -cos(orbit)
            val back = 1.05f * k * cos(lift)
            val wx = poseX - fhx * back; val wy = poseY + (0.38f + 1.05f * sin(lift)) * k; val wz = poseZ - fhz * back
            if (!camInit) { camPos[0] = wx; camPos[1] = wy; camPos[2] = wz; camInit = true }
            val kk = if (dt <= 0f) 1f else 1f - exp(-dt * 7f)
            camPos[0] += (wx - camPos[0]) * kk; camPos[1] += (wy - camPos[1]) * kk; camPos[2] += (wz - camPos[2]) * kk
            camPos[1] = max(camPos[1], sc.floorY + 0.12f)
            ex = camPos[0]; ey = camPos[1]; ez = camPos[2]
            val df = scDf
            val dcp = cos(posePitch)
            df[0] = sin(poseYaw) * dcp; df[1] = sin(posePitch); df[2] = -cos(poseYaw) * dcp
            val ahead = (if (look) 0.3f else 1.6f) * k      // orbiting: keep the drone in the middle
            val tx = poseX + df[0] * ahead - ex; val ty = poseY + df[1] * ahead + 0.05f * k - ey; val tz = poseZ + df[2] * ahead - ez
            val l = sqrt(tx * tx + ty * ty + tz * tz).coerceAtLeast(1e-4f)
            f[0] = tx / l; f[1] = ty / l; f[2] = tz / l
            ux = 0f; uy = 1f; uz = 0f
        } else camInit = false
        val fovNow = if (look) fov else 75f

        GLES30.glUseProgram(program)
        for (i in 0..3) GLES30.glEnableVertexAttribArray(i)
        val fog = sc.env.fog
        GLES30.glClearColor((fog shr 16 and 255) / 255f, (fog shr 8 and 255) / 255f, (fog and 255) / 255f, 1f)

        if (vrMode) {
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
            val half = viewW / 2
            for (eye in 0..1) {
                val off = if (eye == 0) -0.032f else 0.032f
                GLES30.glViewport(eye * half, 0, half, viewH)
                renderView(sc, half, viewH, 90f, ex + rv[0] * off, ey + rv[1] * off, ez + rv[2] * off, f, ux, uy, uz, third)
            }
        } else {
            // Motion blur (Settings): draw off-screen, then smear along the motion. Not in goggles: blur in VR is uncomfortable.
            val blur = Fx.motionBlur > 0 && screenBlur.begin(viewW, viewH)
            if (!blur) GLES30.glViewport(0, 0, viewW, viewH)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
            renderView(sc, viewW, viewH, fovNow, ex, ey, ez, f, ux, uy, uz, third)
            if (blur) screenBlur.end(vp, ex, ey, ez, Fx.shutter)
        }

        if (recorder.isRecording) {
            recorder.drawFrame { w, h ->
                val blur = Fx.motionBlur > 0 && recBlur.begin(w, h)
                if (!blur) GLES30.glViewport(0, 0, w, h)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
                renderView(sc, w, h, fovNow, ex, ey, ez, f, ux, uy, uz, third)
                if (blur) recBlur.end(vp, ex, ey, ez, Fx.shutter)
            }
            GLES30.glViewport(0, 0, viewW, viewH)
        }
    }

    // ---------------------------------------------------------------- scanned drones (Neo / Avata)
    private fun gpuFor(name: String): DroneGpu? {
        droneGpu[name]?.let { return it }
        val m = models[name] ?: return null
        val g = DroneGpu(GpuMesh(m.body), GpuMesh(m.bodyEdges, GLES30.GL_LINES),
            m.props.map { it to arrayOf(GpuMesh(it.tris), GpuMesh(it.edges, GLES30.GL_LINES)) },
            m.gimbal?.let { it to arrayOf(GpuMesh(it.tris), GpuMesh(it.edges, GLES30.GL_LINES)) })
        droneGpu[name] = g
        return g
    }

    /** The scans' noses: Avata and Avata 360 face -Z, Neo faces +Z (as on the portfolio site). */
    private fun noseSign(name: String) = DroneKind.of(name)?.noseSign ?: 1f

    /** Draw body (index 0) or edges (index 1) of the drone, props spinning about their hubs. */
    private fun drawDroneParts(g: DroneGpu, base: FloatArray, part: Int) {
        System.arraycopy(base, 0, model, 0, 16)
        drawWithModel(if (part == 0) g.body else g.edges)
        for ((p, meshes) in g.props) {
            System.arraycopy(base, 0, model, 0, 16)
            Matrix.translateM(model, 0, p.px, p.py, p.pz)
            Matrix.rotateM(model, 0, Math.toDegrees((propAngle * p.dir).toDouble()).toFloat(), 0f, 1f, 0f)
            drawWithModel(meshes[part])
        }
        g.gimbal?.let { (p, meshes) ->
            gimbalModel(base, p)
            drawWithModel(meshes[part])
        }
    }

    /** Gimbal pod: twisted about the drone's side-to-side axis through its pivot. */
    private fun gimbalModel(base: FloatArray, p: DroneModel.Prop) {
        System.arraycopy(base, 0, model, 0, 16)
        Matrix.translateM(model, 0, p.px, p.py, p.pz)
        Matrix.rotateM(model, 0, gimbalDeg, 1f, 0f, 0f)
    }

    private val droneBase = FloatArray(16)

    /** Your own drone in 3rd-person view: solid scan, faint neon outline, ring on the ground below. */
    private val shipGpu = HashMap<String, GpuMesh>()
    private val basis = FloatArray(16); private val baseTmp = FloatArray(16)

    /** Heading: world yaw, or in station mode the station frame (right, up, back). */
    private fun headingInto(m: FloatArray, sc: SceneData) {
        if (sc.upAt != null && !reframe) {
            val U = physics.up; val H = physics.head; val R = scR; physics.right(R)
            Matrix.setIdentityM(basis, 0)
            for (i in 0..2) { basis[i] = R[i]; basis[4 + i] = U[i]; basis[8 + i] = -H[i] }
            Matrix.multiplyMM(baseTmp, 0, m, 0, basis, 0); System.arraycopy(baseTmp, 0, m, 0, 16)
        } else Matrix.rotateM(m, 0, -Math.toDegrees(poseYaw.toDouble()).toFloat(), 0f, 1f, 0f)
    }

    private fun drawDrone(sc: SceneData) {
        val kind = drone
        if (kind.isShip) {      // a real-size ship from the Death Star files: nose follows climb and dive, banks in turns
            val m = shipGpu[kind.key] ?: CityModels.ships[kind.key]?.let { GpuMesh(it.mesh) }?.also { shipGpu[kind.key] = it } ?: return
            Matrix.setIdentityM(droneBase, 0)
            Matrix.translateM(droneBase, 0, poseX, poseY, poseZ)
            headingInto(droneBase, sc)
            Matrix.rotateM(droneBase, 0, Math.toDegrees(posePitch.toDouble()).toFloat() * 0.8f, 1f, 0f, 0f)
            Matrix.rotateM(droneBase, 0, -Math.toDegrees(poseRoll.toDouble()).toFloat() * 1.4f, 0f, 0f, 1f)
            System.arraycopy(droneBase, 0, model, 0, 16)
            drawWithModel(m)
            return
        }
        val g = gpuFor(kind.key) ?: return
        val s = kind.noseSign
        val maxV = physics.mode.maxSpeedKmh / 3.6f * kind.speedMul
        val down = 8f + 18f * min(poseSpeed / maxV, 1f) - Math.toDegrees(posePitch.toDouble()).toFloat() * 0.6f
        val roll = Math.toDegrees(poseRoll.toDouble()).toFloat() * 1.4f
        Matrix.setIdentityM(droneBase, 0)
        Matrix.translateM(droneBase, 0, poseX, poseY, poseZ)
        headingInto(droneBase, sc)
        if (s < 0) Matrix.rotateM(droneBase, 0, 180f, 0f, 1f, 0f)
        Matrix.rotateM(droneBase, 0, -s * down, 1f, 0f, 0f)
        Matrix.rotateM(droneBase, 0, -s * roll, 0f, 0f, 1f)
        val size = kind.size
        Matrix.scaleM(droneBase, 0, size, size, size)
        drawDroneParts(g, droneBase, 0)
        // outline + ground ring (additive)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE); GLES30.glDepthMask(false)
        GLES30.glUniform1f(uFogDen, 0f); GLES30.glUniform1f(uAlpha, 0.4f)
        GLES30.glUniform3f(uTint, 0x3D / 255f, 1f, 0xB0 / 255f)
        drawDroneParts(g, droneBase, 1)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, poseX, (if (poseY > 0f) 0f else sc.floorY) + 0.02f, poseZ)
        val ringScale = (1f + max(0f, poseY) * 0.15f) * kind.size / 0.36f
        Matrix.scaleM(model, 0, ringScale, 1f, ringScale)
        GLES30.glUniform1f(uAlpha, 0.5f)
        shadowRing?.let { drawWithModel(it) }
        GLES30.glUniform3f(uTint, 1f, 1f, 1f); GLES30.glUniform1f(uAlpha, 1f); GLES30.glUniform1f(uFogDen, sc.env.fogDensity)
        GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun buildTitleCone(): FloatArray {
        val b = LowPolyMeshBuilder()
        val segs = 48; val y0 = -1.7f; val y1 = 0.6f; val r0 = 0.35f; val r1 = 2.4f
        for (i in 0 until segs) {
            val a0 = 2 * PIf * i / segs; val a1 = 2 * PIf * (i + 1) / segs
            b.quad(cos(a0) * r0, y0, sin(a0) * r0, cos(a1) * r0, y0, sin(a1) * r0, cos(a1) * r1, y1, sin(a1) * r1, cos(a0) * r1, y1, sin(a0) * r1, 0x0E0E0E, 1f)
        }
        return b.toArray()
    }

    /** Title screen: the rotating GabrielFPV hologram (Neo or Avata) on a light-cone base, right of the menu. */
    private fun drawTitle(dt: Float) {
        titleTime += dt
        val full = Fx.level == Fx.FULL; val off = Fx.level == Fx.OFF; val light = !Palette.dark
        if (full && !holoDragging) holoYaw += dt * 0.35f
        val bg = Palette.bgRgb
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClearColor((bg shr 16 and 255) / 255f, (bg shr 8 and 255) / 255f, (bg and 255) / 255f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val x0 = (viewW * holoLeft).toInt(); val w = (viewW - x0).coerceAtLeast(1)
        GLES30.glViewport(x0, 0, w, viewH)
        Matrix.perspectiveM(proj, 0, 36f, w.toFloat() / viewH.coerceAtLeast(1), 0.1f, 100f)
        val cy = cos(holoPitch); val exx = holoDist * cy * sin(holoYaw); val eyy = holoDist * sin(holoPitch); val ezz = holoDist * cy * cos(holoYaw)
        Matrix.setLookAtM(view, 0, exx, eyy, ezz, 0f, -0.1f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        val col = if (light) 0x007A8A else 0x00F0FF
        val cr = (col shr 16 and 255) / 255f; val cg = (col shr 8 and 255) / 255f; val cb = (col and 255) / 255f

        GLES30.glUseProgram(program)
        for (i in 0..3) GLES30.glEnableVertexAttribArray(i)
        GLES30.glUniform3f(uSunDir, 0.4f, 0.8f, 0.5f); GLES30.glUniform3f(uSunCol, 1f, 1f, 1f); GLES30.glUniform3f(uAmb, 0.55f, 0.6f, 0.65f)
        GLES30.glUniform3f(uFogCol, 0f, 0f, 0f); GLES30.glUniform1f(uFogDen, 0f); GLES30.glUniform3f(uCam, exx, eyy, ezz)
        GLES30.glUniform3f(uTint, 1f, 1f, 1f); GLES30.glUniform1f(uAlpha, 1f)

        // base: light cone + rings
        if (!off) {
            GLES30.glEnable(GLES30.GL_BLEND); GLES30.glDepthMask(false)
            GLES30.glUniform3f(uTint, cr, cg, cb)
            Matrix.setIdentityM(model, 0)
            if (light) {
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA); GLES30.glUniform1f(uAlpha, 0.55f)
            } else {
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE); GLES30.glUniform1f(uAlpha, 1f)
                titleCone?.let { drawWithModel(it) }
            }
            titleRings?.let { drawWithModel(it) }
            GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND)
        }

        val name = holoDrone
        val g = gpuFor(name) ?: return
        // Avata 360 on the title screen: the gimbal shows off its twist every few seconds (Full effects only).
        if (name == DroneKind.AVATA360.key) {
            val cyc = titleTime % 8f
            val tgt = if (full && cyc > 4f) -90f else 0f
            gimbalDeg += (tgt - gimbalDeg).coerceIn(-180f * dt, 180f * dt)
        }
        Matrix.setIdentityM(droneBase, 0)
        Matrix.translateM(droneBase, 0, 0f, 0.55f + (if (full) sin(titleTime * 1.2f) * 0.06f else 0f), 0f)
        Matrix.rotateM(droneBase, 0, if (noseSign(name) < 0) 180f else 0f, 0f, 1f, 0f)
        Matrix.scaleM(droneBase, 0, 3.3f, 3.3f, 3.3f)
        if (off) {
            GLES30.glUniform3f(uTint, 1f, 1f, 1f); GLES30.glUniform1f(uAlpha, 1f)
            drawDroneParts(g, droneBase, 0)
        } else {
            // hologram skin
            GLES30.glUseProgram(holoProgram)
            GLES30.glEnable(GLES30.GL_BLEND); GLES30.glDepthMask(false)
            if (light) GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA) else GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
            GLES30.glUniform3f(hCam, exx, eyy, ezz); GLES30.glUniform3f(hCol, cr, cg, cb)
            GLES30.glUniform1f(hTime, titleTime); GLES30.glUniform1f(hScan, if (full) 1f else 0f); GLES30.glUniform1f(hLight, if (light) 1f else 0f)
            drawHoloParts(g, droneBase)
            GLES30.glUseProgram(program)
        }
        // neon outline with a soft shimmer (well under 3 changes a second)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glDepthMask(false)
        if (light) GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA) else GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        GLES30.glUniform3f(uTint, cr, cg, cb)
        GLES30.glUniform1f(uAlpha, if (full) 0.84f + 0.1f * sin(titleTime * 2.1f) + 0.05f * sin(titleTime * 5.3f) else 0.95f)
        drawDroneParts(g, droneBase, 1)
        GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glViewport(0, 0, viewW, viewH)
    }

    /** Same as drawDroneParts(.., 0) but with the hologram program's matrices. */
    private fun drawHoloParts(g: DroneGpu, base: FloatArray) {
        fun draw(m: GpuMesh) {
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES30.glUniformMatrix4fv(hMvp, 1, false, mvp, 0)
            GLES30.glUniformMatrix4fv(hModel, 1, false, model, 0)
            m.draw()
        }
        System.arraycopy(base, 0, model, 0, 16); draw(g.body)
        for ((p, meshes) in g.props) {
            System.arraycopy(base, 0, model, 0, 16)
            Matrix.translateM(model, 0, p.px, p.py, p.pz)
            Matrix.rotateM(model, 0, Math.toDegrees((propAngle * p.dir).toDouble()).toFloat(), 0f, 1f, 0f)
            draw(meshes[0])
        }
        g.gimbal?.let { (p, meshes) -> gimbalModel(base, p); draw(meshes[0]) }
    }

    private fun handleRecordRequest() {
        val r = recordRequest
        if (r == 0) return
        recordRequest = 0
        if (r > 0 && !recorder.isRecording) {
            val err = recorder.start()
            listener.onRecordingChanged(err == null, err)
        } else if (r < 0 && recorder.isRecording) {
            listener.onRecordingChanged(false, recorder.stop())
        }
    }

    /** Called from GLSurfaceView.queueEvent when the activity pauses, so a recording is saved. */
    fun stopRecordingNow() {
        if (recorder.isRecording) listener.onRecordingChanged(false, recorder.stop())
    }

    private fun setColor(loc: Int, c: Int) =
        GLES30.glUniform3f(loc, (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f)

    private fun drawWithModel(mesh: GpuMesh) {
        Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
        mesh.draw()
    }

    private fun poseModel(p: Pose) {
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, p.x, p.y, p.z)
        if (p.yaw != 0f) Matrix.rotateM(model, 0, p.yaw, 0f, 1f, 0f)
        if (p.tilt != 0f) Matrix.rotateM(model, 0, p.tilt, 1f, 0f, 0f)
        if (p.roll != 0f) Matrix.rotateM(model, 0, p.roll, 0f, 0f, 1f)
        if (p.sx != 1f || p.sy != 1f || p.sz != 1f) Matrix.scaleM(model, 0, p.sx, p.sy, p.sz)
    }

    private fun renderView(
        sc: SceneData, w: Int, h: Int, fovY: Float,
        ex: Float, ey: Float, ez: Float, f: FloatArray, ux: Float, uy: Float, uz: Float, drawOwnDrone: Boolean = false,
    ) {
        Matrix.perspectiveM(proj, 0, fovY, w.toFloat() / h.coerceAtLeast(1), 0.05f, sc.far)
        Matrix.setLookAtM(view, 0, ex, ey, ez, ex + f[0], ey + f[1], ez + f[2], ux, uy, uz)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        val env = sc.env
        GLES30.glUniform3f(uSunDir, env.sunDir[0], env.sunDir[1], env.sunDir[2])
        setColor(uSunCol, env.sun); setColor(uAmb, env.ambient); setColor(uFogCol, env.fog)
        // lit windows: none by day, some at golden hour, most at night (from how bright the sun is)
        val sunLum = (0.3f * (env.sun shr 16 and 255) + 0.59f * (env.sun shr 8 and 255) + 0.11f * (env.sun and 255)) / 255f
        GLES30.glUniform1f(uNight, ((0.95f - sunLum) / 0.5f).coerceIn(0f, 1f))
        GLES30.glUniform3f(uCam, ex, ey, ez)
        GLES30.glUniform1f(uAlpha, 1f)
        GLES30.glUniform3f(uTint, 1f, 1f, 1f)

        // Sky dome follows the camera
        GLES30.glDepthMask(false)
        GLES30.glUniform1f(uFogDen, 0f)
        Matrix.setIdentityM(model, 0); Matrix.translateM(model, 0, ex, ey, ez); Matrix.scaleM(model, 0, 500f, 500f, 500f)
        skyMesh?.let { drawWithModel(it) }
        GLES30.glDepthMask(true)

        // Solid world
        GLES30.glUniform1f(uFogDen, env.fogDensity)
        Matrix.setIdentityM(model, 0)
        solidMesh?.let { drawWithModel(it) }
        for (i in sc.dynamics.indices) {
            val d = sc.dynamics[i]
            if (d.glow || !d.pose.visible) continue
            poseModel(d.pose); drawWithModel(dynMeshes[i])
        }
        // Co-op friend's drone
        val link = coop
        if (link != null && link.peerFresh()) {
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, link.peerX, link.peerY, link.peerZ)
            Matrix.rotateM(model, 0, -Math.toDegrees(link.peerYaw.toDouble()).toFloat(), 0f, 1f, 0f)
            Matrix.scaleM(model, 0, 1.5f, 1.5f, 1.5f)
            peerMesh?.let { drawWithModel(it) }
        }
        if (drawOwnDrone) drawDrone(sc)

        // Additive glow (light beams, pyro, sun)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        GLES30.glDepthMask(false)
        GLES30.glUniform1f(uFogDen, 0f)
        GLES30.glUniform1f(uAlpha, if (Fx.level == Fx.FULL) 0.4f + 0.06f * sin(sceneTime * 2.2f) else 0.4f)  // slow pulse
        Matrix.setIdentityM(model, 0)
        glowMesh?.let { drawWithModel(it) }
        for (i in sc.dynamics.indices) {
            val d = sc.dynamics[i]
            if (!d.glow || !d.pose.visible) continue
            poseModel(d.pose); drawWithModel(dynMeshes[i])
        }
        GLES30.glUniform1f(uAlpha, 0.85f)
        for (i in sc.dynamics.indices) {
            val l = dynLines.getOrNull(i) ?: continue
            if (!sc.dynamics[i].pose.visible) continue
            poseModel(sc.dynamics[i].pose); drawWithModel(l)
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUniform1f(uAlpha, 1f)
    }
}
