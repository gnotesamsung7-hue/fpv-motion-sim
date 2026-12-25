package com.markdave.fpvsim.desktop

import android.opengl.GLES30
import android.opengl.Matrix
import com.markdave.fpvsim.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One vertex buffer of triangles (same as the phone app's GpuMesh). Built from 10 floats per vertex (LowPolyMeshBuilder), stored on the graphics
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

    fun release() { if (count > 0) GLES30.glDeleteBuffers(1, vbo, 0) }
}

/**
 * Draws a level and flies the drone: the same shaders, camera, station "down", ships, ENGAGE autopilot and
 * motion blur as the phone app (FpvGlRenderer), without the phone-only parts (360 look, Reframe, VR, recording, co-op).
 */
class Scene(private val models: Map<String, DroneModel>) : FlightEvents {
    val physics = FpvPhysicsEngine()
    var scenario = Scenario.GAPS; var tier = GapTier.MEDIUM
    var drone = DroneKind.AVATA; var thirdPerson = false
    var rateMode = RateMode.NORMAL
    var blurLevel = 0                       // 0 off, 1 normal, 2 strong (off by default: laptops without a gaming GPU)
    var renderScale = 1f                    // the 3D view is drawn at this share of the window size, then scaled up (Main sets it from the fps)
    var data: SceneData? = null; private set
    var sceneTime = 0f; private set
    var gaps = 0; var streak = 0; var bestStreak = 0
    var onToast: (String, Int) -> Unit = { _, _ -> }

    private var program = 0
    private var uMvp = 0; private var uModel = 0; private var uSunDir = 0; private var uSunCol = 0; private var uAmb = 0
    private var uFogCol = 0; private var uFogDen = 0; private var uCam = 0; private var uAlpha = 0; private var uTint = 0; private var uNight = 0
    private val proj = FloatArray(16); private val view = FloatArray(16); private val vp = FloatArray(16)
    private val model = FloatArray(16); private val mvp = FloatArray(16)
    private var solidMesh: GpuMesh? = null; private var glowMesh: GpuMesh? = null; private var skyMesh: GpuMesh? = null
    private val dynMeshes = ArrayList<GpuMesh>(); private val dynLines = ArrayList<GpuMesh?>()
    private class DroneGpu(val body: GpuMesh, val edges: GpuMesh, val props: List<Pair<DroneModel.Prop, Array<GpuMesh>>>, val gimbal: Pair<DroneModel.Prop, Array<GpuMesh>>?)
    private val droneGpu = HashMap<String, DroneGpu>(); private val shipGpu = HashMap<String, GpuMesh>()
    private var shadowRing: GpuMesh? = null
    private var propAngle = 0f
    private val blur = MotionBlur()
    private val camPos = FloatArray(3); private var camInit = false
    private var poseX = 0f; private var poseY = 0f; private var poseZ = 0f; private var poseYaw = 0f; private var posePitch = 0f; private var poseRoll = 0f; private var poseSpeed = 0f

    // same shaders as the phone app (compiled as GLSL 330 by the GLES30 stand-in)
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

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Shader error: " + GLES30.glGetShaderInfoLog(s))
        return s
    }

    fun initGl() {
        program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(program, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(program)
        uMvp = GLES30.glGetUniformLocation(program, "uMVP"); uModel = GLES30.glGetUniformLocation(program, "uModel")
        uSunDir = GLES30.glGetUniformLocation(program, "uSunDir"); uSunCol = GLES30.glGetUniformLocation(program, "uSunCol")
        uAmb = GLES30.glGetUniformLocation(program, "uAmb"); uFogCol = GLES30.glGetUniformLocation(program, "uFogCol")
        uFogDen = GLES30.glGetUniformLocation(program, "uFogDen"); uCam = GLES30.glGetUniformLocation(program, "uCam")
        uNight = GLES30.glGetUniformLocation(program, "uNight")
        uAlpha = GLES30.glGetUniformLocation(program, "uAlpha"); uTint = GLES30.glGetUniformLocation(program, "uTint")
        shadowRing = GpuMesh(LowPolyMeshBuilder().apply { flatRing(0.22f, 0.29f, 0x3DFFB0) }.toArray())
    }

    // ---------------------------------------------------------------- level
    fun build() {
        val d = Scenarios.build(scenario, tier)
        solidMesh?.release(); glowMesh?.release(); skyMesh?.release()
        dynMeshes.forEach { it.release() }; dynMeshes.clear(); dynLines.forEach { it?.release() }; dynLines.clear()
        solidMesh = GpuMesh(d.solid); glowMesh = GpuMesh(d.glow); skyMesh = GpuMesh(buildSky(d.env))
        d.solid = FloatArray(0)             // on the graphics chip now
        d.dynamics.forEach { dyn -> dynMeshes.add(GpuMesh(dyn.mesh)); dynLines.add(dyn.lines?.let { GpuMesh(it, GLES30.GL_LINES) }) }
        GpuMesh.freeStaging()
        data = d
        sceneTime = 0f; gaps = 0; bestStreak = 0
        reset()
    }

    /** Quezon City time of day: new sky and light on the same level (no rebuild). */
    fun refreshEnv() {
        val d = data ?: return
        d.env = Scenarios.qcEnv()
        skyMesh?.release(); skyMesh = GpuMesh(buildSky(d.env)); GpuMesh.freeStaging()
    }

    fun reset() {
        val d = data ?: return
        physics.ceiling = d.ceiling; physics.shell = d.shell; physics.upAt = d.upAt; setOrbit(d)
        auto = null; engageState = 0
        physics.reset(d.spawn[0], d.spawn[1], d.spawn[2], d.spawn[3])
        d.gaps.forEach { it.inside = false }
        streak = 0; camInit = false
        blur.forget()
    }

    private fun setOrbit(d: SceneData) { physics.orbitGM = d.orbitGM; physics.orbitR0 = 560f; physics.orbitR1 = 600f; physics.orbitSurface = 500f }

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
                b.quad(x(t0, p0), cos(t0), z(t0, p0), x(t0, p1), cos(t0), z(t0, p1), x(t1, p1), cos(t1), z(t1, p1), x(t1, p0), cos(t1), z(t1, p0), col, 1f)
            }
        }
        return b.toArray()
    }

    // ---------------------------------------------------------------- flying
    /** One frame of flight: ships move, then the drone (autopilot or your input). */
    fun step(dt: Float, thr: Float, pitchDeg: Float, rollDeg: Float, joyX: Float, joyY: Float) {
        val d = data ?: return
        sceneTime += dt
        d.dynamics.forEach { it.update(sceneTime) }
        physics.mode = rateMode
        if (physics.kind != drone) physics.kind = drone
        physics.ceiling = d.ceiling; physics.shell = d.shell; physics.upAt = d.upAt; setOrbit(d)
        if (!autoStep(d, dt)) physics.step(dt, thr, pitchDeg, rollDeg, joyX, joyY, d.colliders, d.gaps, this, d.floorY)
        poseX = physics.x; poseY = physics.y; poseZ = physics.z
        poseYaw = physics.yaw; posePitch = physics.camPitch; poseRoll = physics.camRoll; poseSpeed = physics.speed
        propAngle += dt * 28f
    }

    /** Height above the ground, or above the station surface on the Death Star. */
    fun altitude(): Float {
        val sh = data?.shell ?: return physics.y
        val x = physics.x - sh.cx; val y = physics.y - sh.cy; val z = physics.z - sh.cz
        val r = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-3f)
        return r - sh.radius(x / r, y / r, z / r)
    }

    /** Distance to the nearest chase target (cars or ships), 99 = none. */
    fun targetDistance(): Float {
        var best = 99f
        for (t in data?.targets ?: emptyList()) {
            val p = t.pose
            val dx = physics.x - p.x; val dy = physics.y - (p.y + 0.7f); val dz = physics.z - p.z
            best = min(best, sqrt(dx * dx + dy * dy + dz * dz))
        }
        return best
    }

    override fun onGapCleared(label: String) { gaps++; streak++; bestStreak = max(bestStreak, streak); onToast("✔ $label", 0x3DFFB0) }
    override fun onGapMissed(label: String) { streak = 0; onToast("✖ $label missed", 0xFF5A4E) }
    override fun onClip() { streak = 0; onToast("BUMP", 0xFFB347) }

    // ---------------------------------------------------------------- ENGAGE autopilot (Death Star tunnel), as on the phone
    var engageRequested = false
    var engageState = 0; private set          // 0 nothing, 1 near the tunnel (ENGAGE offered), 2 flying itself
    private var auto: AutoPilot? = null
    private var autoDist = 0f; private var autoSpeed = 0f; private var autoSlow = false
    private val autoOut = FloatArray(6)
    private fun wrapPi(a: Float): Float { var v = a; while (v > PIf) v -= 2 * PIf; while (v < -PIf) v += 2 * PIf; return v }

    private fun autoStep(sc: SceneData, dt: Float): Boolean {
        val e = sc.engage
        if (e == null) { auto = null; engageState = 0; engageRequested = false; return false }
        if (auto == null) {
            val dx = physics.x - e.x; val dy = physics.y - e.y; val dz = physics.z - e.z
            val near = physics.x > e.outsideX && dx * dx + dy * dy + dz * dz < e.radius * e.radius && physics.radius <= 3.5f
            engageState = if (near) 1 else 0
            if (!engageRequested) return false
            engageRequested = false
            if (!near) return false
            val pts = ArrayList<FloatArray>()
            pts.add(floatArrayOf(physics.x, physics.y, physics.z))
            val f = FloatArray(3); physics.forward(f)
            val t = e.path[0]
            if (f[0] * (t[0] - physics.x) + f[1] * (t[1] - physics.y) + f[2] * (t[2] - physics.z) > 0f)
                pts.add(floatArrayOf(physics.x + f[0] * 12f, physics.y + f[1] * 12f, physics.z + f[2] * 12f))
            if (e.needsApproach(physics.x, physics.y, physics.z)) pts.add(e.approach)
            pts.addAll(e.path)
            auto = AutoPilot(pts); autoDist = 0f; autoSpeed = max(physics.speed, 5f); autoSlow = false
        } else if (engageRequested) {
            engageRequested = false
            auto = null; engageState = 0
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
        physics.follow(autoOut[0], autoOut[1], autoOut[2], autoOut[3], autoOut[4], autoOut[5], if (done || sc.upAt != null) 0f else roll, if (done) 0f else autoSpeed)
        if (done) { auto = null; engageState = 0; sc.gaps.forEach { it.inside = false } }
        return true
    }

    // ---------------------------------------------------------------- drawing
    private val fwd = FloatArray(3)
    private val scR = FloatArray(3); private val scDf = FloatArray(3)     // scratch vectors reused every frame

    /** Flight camera (FPV or behind; station "down" on the Death Star), then the view with motion blur. */
    fun draw(w: Int, h: Int, dt: Float) {
        val sc = data ?: return
        val f = fwd
        val camYaw = poseYaw; val camPitch = posePitch; val camRoll = poseRoll
        val cp = cos(camPitch)
        f[0] = sin(camYaw) * cp; f[1] = sin(camPitch); f[2] = -cos(camYaw) * cp
        val rx = cos(camYaw); val rz = sin(camYaw)
        val ux0 = 0f * f[2] - rz * f[1]; val uy0 = rz * f[0] - rx * f[2]; val uz0 = rx * f[1] - 0f * f[0]
        val cr = cos(camRoll); val sr = sin(camRoll)
        var ux = ux0 * cr + rx * sr; var uy = uy0 * cr; var uz = uz0 * cr + rz * sr
        var ex = poseX; var ey = poseY; var ez = poseZ
        val third = thirdPerson
        val k = if (drone.isShip) drone.size * 1.43f else 1f
        if (sc.upAt != null) {
            val U = physics.up; val H = physics.head; val R = scR; physics.right(R)
            val cp2 = cos(camPitch); val sp2 = sin(camPitch)
            for (i in 0..2) f[i] = H[i] * cp2 + U[i] * sp2
            ux = (U[0] * cp2 - H[0] * sp2) * cr + R[0] * sr
            uy = (U[1] * cp2 - H[1] * sp2) * cr + R[1] * sr
            uz = (U[2] * cp2 - H[2] * sp2) * cr + R[2] * sr
            if (third) {
                val back = 1.05f * k; val upOff = 0.38f * k
                chase(poseX - H[0] * back + U[0] * upOff, poseY - H[1] * back + U[1] * upOff, poseZ - H[2] * back + U[2] * upOff, dt)
                ex = camPos[0]; ey = camPos[1]; ez = camPos[2]
                val df = scDf; physics.forward(df)
                val ahead = 1.6f * k
                aim(f, poseX + df[0] * ahead + U[0] * 0.05f * k - ex, poseY + df[1] * ahead + U[1] * 0.05f * k - ey, poseZ + df[2] * ahead + U[2] * 0.05f * k - ez)
                ux = U[0]; uy = U[1]; uz = U[2]
            } else camInit = false
        } else if (third) {
            val fhx = sin(poseYaw); val fhz = -cos(poseYaw)
            chase(poseX - fhx * 1.05f * k, poseY + 0.38f * k, poseZ - fhz * 1.05f * k, dt)
            camPos[1] = max(camPos[1], sc.floorY + 0.12f)
            ex = camPos[0]; ey = camPos[1]; ez = camPos[2]
            val dcp = cos(posePitch)
            val ahead = 1.6f * k
            aim(f, poseX + sin(poseYaw) * dcp * ahead - ex, poseY + sin(posePitch) * ahead + 0.05f * k - ey, poseZ - cos(poseYaw) * dcp * ahead - ez)
            ux = 0f; uy = 1f; uz = 0f
        } else camInit = false

        GLES30.glUseProgram(program)
        for (i in 0..3) GLES30.glEnableVertexAttribArray(i)
        val fog = sc.env.fog
        GLES30.glClearColor((fog shr 16 and 255) / 255f, (fog shr 8 and 255) / 255f, (fog and 255) / 255f, 1f)
        val sw = maxOf(1, (w * renderScale).toInt()); val sh = maxOf(1, (h * renderScale).toInt())
        val offscreen = blur.begin(sw, sh)               // draw smaller, then scale up to the window (much less work for the GPU)
        if (!offscreen) GLES30.glViewport(0, 0, w, h)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        renderView(sc, if (offscreen) sw else w, if (offscreen) sh else h, 75f, ex, ey, ez, f, ux, uy, uz, third)
        if (offscreen) { if (blurLevel > 0) blur.end(vp, ex, ey, ez, if (blurLevel >= 2) 1.0f else 0.5f, w, h) else blur.endPlain(w, h) }
    }

    private fun chase(wx: Float, wy: Float, wz: Float, dt: Float) {
        if (!camInit) { camPos[0] = wx; camPos[1] = wy; camPos[2] = wz; camInit = true }
        val kk = if (dt <= 0f) 1f else 1f - exp(-dt * 7f)
        camPos[0] += (wx - camPos[0]) * kk; camPos[1] += (wy - camPos[1]) * kk; camPos[2] += (wz - camPos[2]) * kk
    }

    private fun aim(f: FloatArray, tx: Float, ty: Float, tz: Float) {
        val l = sqrt(tx * tx + ty * ty + tz * tz).coerceAtLeast(1e-4f)
        f[0] = tx / l; f[1] = ty / l; f[2] = tz / l
    }

    /** Free camera (title screen): look from (ex, ey, ez) at (tx, ty, tz). */
    fun drawFrom(w: Int, h: Int, ex: Float, ey: Float, ez: Float, tx: Float, ty: Float, tz: Float, ux: Float = 0f, uy: Float = 1f, uz: Float = 0f) {
        val sc = data ?: return
        val f = fwd; aim(f, tx - ex, ty - ey, tz - ez)
        GLES30.glUseProgram(program)
        for (i in 0..3) GLES30.glEnableVertexAttribArray(i)
        val fog = sc.env.fog
        GLES30.glClearColor((fog shr 16 and 255) / 255f, (fog shr 8 and 255) / 255f, (fog and 255) / 255f, 1f)
        val sw = maxOf(1, (w * renderScale).toInt()); val sh = maxOf(1, (h * renderScale).toInt())
        val offscreen = blur.begin(sw, sh)
        if (!offscreen) GLES30.glViewport(0, 0, w, h)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        renderView(sc, if (offscreen) sw else w, if (offscreen) sh else h, 60f, ex, ey, ez, f, ux, uy, uz, false)
        if (offscreen) blur.endPlain(w, h)
    }

    private fun setColor(loc: Int, c: Int) = GLES30.glUniform3f(loc, (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f)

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

    private fun renderView(sc: SceneData, w: Int, h: Int, fovY: Float, ex: Float, ey: Float, ez: Float, f: FloatArray, ux: Float, uy: Float, uz: Float, drawOwnDrone: Boolean) {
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
        GLES30.glUniform1f(uAlpha, 1f); GLES30.glUniform3f(uTint, 1f, 1f, 1f)
        GLES30.glDepthMask(false); GLES30.glUniform1f(uFogDen, 0f)
        Matrix.setIdentityM(model, 0); Matrix.translateM(model, 0, ex, ey, ez); Matrix.scaleM(model, 0, 500f, 500f, 500f)
        skyMesh?.let { drawWithModel(it) }
        GLES30.glDepthMask(true)
        GLES30.glUniform1f(uFogDen, env.fogDensity)
        Matrix.setIdentityM(model, 0)
        solidMesh?.let { drawWithModel(it) }
        for (i in sc.dynamics.indices) {
            val d = sc.dynamics[i]
            if (d.glow || !d.pose.visible) continue
            poseModel(d.pose); drawWithModel(dynMeshes[i])
        }
        if (drawOwnDrone) drawDrone(sc)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE); GLES30.glDepthMask(false)
        GLES30.glUniform1f(uFogDen, 0f); GLES30.glUniform1f(uAlpha, 0.4f + 0.06f * sin(sceneTime * 2.2f))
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
        GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND); GLES30.glUniform1f(uAlpha, 1f)
    }

    // ---------------------------------------------------------------- your drone or ship (Behind view)
    private val droneBase = FloatArray(16); private val basis = FloatArray(16); private val baseTmp = FloatArray(16)

    private fun gpuFor(name: String): DroneGpu? {
        droneGpu[name]?.let { return it }
        val m = models[name] ?: return null
        val g = DroneGpu(GpuMesh(m.body), GpuMesh(m.bodyEdges, GLES30.GL_LINES),
            m.props.map { it to arrayOf(GpuMesh(it.tris), GpuMesh(it.edges, GLES30.GL_LINES)) },
            m.gimbal?.let { it to arrayOf(GpuMesh(it.tris), GpuMesh(it.edges, GLES30.GL_LINES)) })
        droneGpu[name] = g
        return g
    }

    private fun headingInto(m: FloatArray, sc: SceneData) {
        if (sc.upAt != null) {
            val U = physics.up; val H = physics.head; val R = scR; physics.right(R)
            Matrix.setIdentityM(basis, 0)
            for (i in 0..2) { basis[i] = R[i]; basis[4 + i] = U[i]; basis[8 + i] = -H[i] }
            Matrix.multiplyMM(baseTmp, 0, m, 0, basis, 0); System.arraycopy(baseTmp, 0, m, 0, 16)
        } else Matrix.rotateM(m, 0, -Math.toDegrees(poseYaw.toDouble()).toFloat(), 0f, 1f, 0f)
    }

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
            System.arraycopy(base, 0, model, 0, 16)
            Matrix.translateM(model, 0, p.px, p.py, p.pz)
            drawWithModel(meshes[part])
        }
    }

    private fun drawDrone(sc: SceneData) {
        val kind = drone
        if (kind.isShip) {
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
        Matrix.scaleM(droneBase, 0, kind.size, kind.size, kind.size)
        drawDroneParts(g, droneBase, 0)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE); GLES30.glDepthMask(false)
        GLES30.glUniform1f(uFogDen, 0f); GLES30.glUniform1f(uAlpha, 0.4f)
        GLES30.glUniform3f(uTint, 0x3D / 255f, 1f, 0xB0 / 255f)
        drawDroneParts(g, droneBase, 1)
        if (sc.upAt == null) {
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, poseX, (if (poseY > 0f) 0f else sc.floorY) + 0.02f, poseZ)
            val ringScale = (1f + max(0f, poseY) * 0.15f) * kind.size / 0.36f
            Matrix.scaleM(model, 0, ringScale, 1f, ringScale)
            GLES30.glUniform1f(uAlpha, 0.5f)
            shadowRing?.let { drawWithModel(it) }
        }
        GLES30.glUniform3f(uTint, 1f, 1f, 1f); GLES30.glUniform1f(uAlpha, 1f); GLES30.glUniform1f(uFogDen, sc.env.fogDensity)
        GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND)
    }
}
