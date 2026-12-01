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
import kotlin.math.sin

/** One vertex buffer of flat-shaded triangles (10 floats per vertex). */
class GpuMesh(data: FloatArray) {
    val count = data.size / LowPolyMeshBuilder.FLOATS_PER_VERTEX
    private val vbo = IntArray(1)

    init {
        if (count > 0) {
            GLES30.glGenBuffers(1, vbo, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
            val fb = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            fb.put(data).position(0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, fb, GLES30.GL_STATIC_DRAW)
        }
    }

    fun draw() {
        if (count == 0) return
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        val stride = LowPolyMeshBuilder.FLOATS_PER_VERTEX * 4
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 24)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 36)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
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

    private var scene: SceneData? = null
    private var builtScenario: Scenario? = null
    private var builtTier: GapTier? = null
    private var solidMesh: GpuMesh? = null
    private var glowMesh: GpuMesh? = null
    private var skyMesh: GpuMesh? = null
    private var peerMesh: GpuMesh? = null
    private val dynMeshes = ArrayList<GpuMesh>()

    private var program = 0
    private var uMvp = 0; private var uModel = 0; private var uSunDir = 0; private var uSunCol = 0; private var uAmb = 0
    private var uFogCol = 0; private var uFogDen = 0; private var uCam = 0; private var uAlpha = 0

    private val proj = FloatArray(16); private val view = FloatArray(16); private val vp = FloatArray(16)
    private val model = FloatArray(16); private val mvp = FloatArray(16)
    private var viewW = 1; private var viewH = 1
    private var lastNs = 0L
    private var fpsCount = 0; private var fpsStart = 0L
    private val recorder = FlightRecorder(context)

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
            vCol = aCol; vEmit = aEmit;
            gl_Position = uMVP * vec4(aPos, 1.0);
        }"""

    private val fs = """#version 300 es
        precision mediump float;
        in vec3 vNor; in vec3 vCol; in float vEmit; in vec3 vWorld;
        uniform vec3 uSunDir; uniform vec3 uSunCol; uniform vec3 uAmb;
        uniform vec3 uFogCol; uniform float uFogDen; uniform vec3 uCam; uniform float uAlpha;
        out vec4 outColor;
        void main() {
            vec3 n = normalize(vNor);
            if (!gl_FrontFacing) n = -n;
            float d = max(dot(n, normalize(uSunDir)), 0.0);
            float hemi = 0.55 + 0.45 * n.y;
            vec3 lit = vCol * (uAmb * hemi * 0.8 + uSunCol * d * 0.75);
            vec3 c = mix(lit, vCol, vEmit);
            float dist = length(vWorld - uCam);
            float f = 1.0 - exp(-uFogDen * dist);
            f *= (1.0 - 0.6 * vEmit);
            c = mix(c, uFogCol, clamp(f, 0.0, 1.0));
            outColor = vec4(c, uAlpha);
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
        uCam = GLES30.glGetUniformLocation(program, "uCam")
        uAlpha = GLES30.glGetUniformLocation(program, "uAlpha")
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        // The GL context is new: any old buffers are gone, so rebuild everything.
        builtScenario = null; solidMesh = null; glowMesh = null; skyMesh = null; dynMeshes.clear()
        peerMesh = GpuMesh(LowPolyMeshBuilder().apply { droneModel(0xFF8A20) }.toArray())
        lastNs = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width; viewH = height
    }

    // ---------------------------------------------------------------- scene management
    private fun ensureScene() {
        val s = requestedScenario; val t = requestedTier
        if (builtScenario == s && (s != Scenario.GAPS || builtTier == t)) return
        val data = Scenarios.build(s, t)
        solidMesh?.release(); glowMesh?.release(); skyMesh?.release()
        dynMeshes.forEach { it.release() }; dynMeshes.clear()
        solidMesh = GpuMesh(data.solid)
        glowMesh = GpuMesh(data.glow)
        skyMesh = GpuMesh(buildSky(data.env))
        data.dynamics.forEach { dynMeshes.add(GpuMesh(it.mesh)) }
        scene = data
        builtScenario = s; builtTier = t
        sceneTime = 0f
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
        lastNs = now
        fpsCount++
        if (now - fpsStart > 1_000_000_000L) { Telemetry.fps = fpsCount; fpsCount = 0; fpsStart = now }

        ensureScene()
        val sc = scene ?: return
        handleRecordRequest()

        val link = coop
        sceneTime = if (link != null && link.followHostClock()) link.hostSceneTime() else sceneTime + dt
        sc.dynamics.forEach { it.update(sceneTime) }

        if (resetRequested) {
            resetRequested = false
            physics.reset(sc.spawn[0], sc.spawn[1], sc.spawn[2], sc.spawn[3])
            sc.gaps.forEach { it.inside = false }
        }

        physics.mode = rateMode
        val phone = RemoteInput.active
        val usb = !phone && ControllerState.usbActive
        val thr = if (phone) RemoteInput.throttle else if (usb) ControllerState.throttle else TouchInput.throttle
        physics.step(
            dt, thr,
            if (phone) RemoteInput.pitchDeg else if (usb) ControllerState.pitchDeg else TouchInput.pitchDeg,
            if (phone) RemoteInput.rollDeg else if (usb) ControllerState.rollDeg else TouchInput.rollDeg,
            if (phone) RemoteInput.joyX else if (usb) ControllerState.joyX else TouchInput.joyX,
            if (phone) RemoteInput.joyY else if (usb) ControllerState.joyY else TouchInput.joyY,
            sc.colliders, sc.gaps, this, sc.floorY,
        )
        Telemetry.speedKmh = physics.speed * 3.6f
        Telemetry.altitudeM = physics.y
        Telemetry.throttlePct = thr * 100f
        Telemetry.pitchDeg = Math.toDegrees(physics.camPitch.toDouble()).toFloat()
        Telemetry.rollDeg = Math.toDegrees(physics.camRoll.toDouble()).toFloat()
        Telemetry.proximityM = physics.nearestObstacle

        link?.publishLocal(physics.x, physics.y, physics.z, physics.yaw, sceneTime, sc.scenario.ordinal, requestedTier.ordinal)

        // Camera vectors
        val f = FloatArray(3); physics.forward(f)
        val rx = cos(physics.yaw); val rz = sin(physics.yaw)
        val ux0 = 0f * f[2] - rz * f[1]; val uy0 = rz * f[0] - rx * f[2]; val uz0 = rx * f[1] - 0f * f[0]
        val cr = cos(physics.camRoll); val sr = sin(physics.camRoll)
        val ux = ux0 * cr + rx * sr; val uy = uy0 * cr; val uz = uz0 * cr + rz * sr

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
                renderView(sc, half, viewH, 90f, physics.x + rx * off, physics.y, physics.z + rz * off, f, ux, uy, uz)
            }
        } else {
            GLES30.glViewport(0, 0, viewW, viewH)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
            renderView(sc, viewW, viewH, 75f, physics.x, physics.y, physics.z, f, ux, uy, uz)
        }

        if (recorder.isRecording) {
            recorder.drawFrame { w, h ->
                GLES30.glViewport(0, 0, w, h)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
                renderView(sc, w, h, 75f, physics.x, physics.y, physics.z, f, ux, uy, uz)
            }
            GLES30.glViewport(0, 0, viewW, viewH)
        }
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
        if (p.sx != 1f || p.sy != 1f || p.sz != 1f) Matrix.scaleM(model, 0, p.sx, p.sy, p.sz)
    }

    private fun renderView(
        sc: SceneData, w: Int, h: Int, fovY: Float,
        ex: Float, ey: Float, ez: Float, f: FloatArray, ux: Float, uy: Float, uz: Float,
    ) {
        Matrix.perspectiveM(proj, 0, fovY, w.toFloat() / h.coerceAtLeast(1), 0.05f, 700f)
        Matrix.setLookAtM(view, 0, ex, ey, ez, ex + f[0], ey + f[1], ez + f[2], ux, uy, uz)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        val env = sc.env
        GLES30.glUniform3f(uSunDir, env.sunDir[0], env.sunDir[1], env.sunDir[2])
        setColor(uSunCol, env.sun); setColor(uAmb, env.ambient); setColor(uFogCol, env.fog)
        GLES30.glUniform3f(uCam, ex, ey, ez)
        GLES30.glUniform1f(uAlpha, 1f)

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

        // Additive glow (light beams, pyro, sun)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        GLES30.glDepthMask(false)
        GLES30.glUniform1f(uFogDen, 0f)
        GLES30.glUniform1f(uAlpha, 0.4f)
        Matrix.setIdentityM(model, 0)
        glowMesh?.let { drawWithModel(it) }
        for (i in sc.dynamics.indices) {
            val d = sc.dynamics[i]
            if (!d.glow || !d.pose.visible) continue
            poseModel(d.pose); drawWithModel(dynMeshes[i])
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUniform1f(uAlpha, 1f)
    }
}
