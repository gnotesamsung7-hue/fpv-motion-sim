package com.markdave.fpvsim

import android.opengl.GLES30
import android.opengl.Matrix

/**
 * Camera motion blur, like a film camera's shutter: the 3D view is drawn into an off-screen 4x anti-aliased
 * buffer, then each pixel is smeared along the path it moved on screen since the previous frame
 * (found from its depth and last frame's camera). Moving forward streaks the edges and keeps the centre sharp;
 * turning smears sideways. Things that move with the camera (a ship you are chasing) stay sharp.
 * One instance per output size (screen, video recording). Needs OpenGL ES 3.0 (the app's minimum).
 */
class MotionBlur {
    private var w = 0; private var h = 0
    private var msFbo = 0; private var msColor = 0; private var msDepth = 0
    private var outFbo = 0; private var colorTex = 0; private var depthTex = 0
    private var program = 0
    private var uColor = 0; private var uDepth = 0; private var uReproj = 0; private var uShutter = 0; private var uMaxLen = 0
    private var ok = true
    private val prevVp = FloatArray(16); private var havePrev = false
    private val prevCam = FloatArray(3)
    private val inv = FloatArray(16); private val reproj = FloatArray(16)

    private val vs = """#version 300 es
        out vec2 vUv;
        void main() {
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            vUv = p;
            gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
        }"""

    // 12 taps along the motion, offset by a per-pixel noise so the copies blend into a smooth streak (no steps)
    private val fs = """#version 300 es
        precision highp float;
        in vec2 vUv; out vec4 outColor;
        uniform sampler2D uColor; uniform sampler2D uDepth;
        uniform mat4 uReproj;      // this frame's clip space -> last frame's clip space
        uniform float uShutter; uniform float uMaxLen;
        void main() {
            float d = texture(uDepth, vUv).r;
            vec4 prev = uReproj * vec4(vUv * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
            vec2 prevUv = prev.xy / max(prev.w, 1e-6) * 0.5 + 0.5;
            vec2 v = (vUv - prevUv) * uShutter;
            float len = length(v);
            if (len > uMaxLen) v *= uMaxLen / len;
            if (len < 0.0008) { outColor = vec4(texture(uColor, vUv).rgb, 1.0); return; }
            float noise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
            vec3 c = vec3(0.0);
            for (int i = 0; i < 12; i++) {
                float t = (float(i) + noise) / 12.0 - 0.5;
                c += texture(uColor, vUv + v * t).rgb;
            }
            outColor = vec4(c / 12.0, 1.0);
        }"""

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val r = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, r, 0)
        if (r[0] == 0) throw RuntimeException("Blur shader: " + GLES30.glGetShaderInfoLog(s))
        return s
    }

    /** Call after a new GL context: everything old is gone. */
    fun reset() { w = 0; h = 0; program = 0; ok = true; havePrev = false }

    private fun setup(width: Int, height: Int): Boolean {
        if (!ok) return false
        if (width == w && height == h && program != 0) return true
        release()
        try {
            if (program == 0) {
                program = GLES30.glCreateProgram()
                GLES30.glAttachShader(program, compile(GLES30.GL_VERTEX_SHADER, vs))
                GLES30.glAttachShader(program, compile(GLES30.GL_FRAGMENT_SHADER, fs))
                GLES30.glLinkProgram(program)
                uColor = GLES30.glGetUniformLocation(program, "uColor"); uDepth = GLES30.glGetUniformLocation(program, "uDepth")
                uReproj = GLES30.glGetUniformLocation(program, "uReproj")
                uShutter = GLES30.glGetUniformLocation(program, "uShutter"); uMaxLen = GLES30.glGetUniformLocation(program, "uMaxLen")
            }
            val ids = IntArray(2)
            // the picture and its depth, readable by the blur pass
            GLES30.glGenTextures(2, ids, 0); colorTex = ids[0]; depthTex = ids[1]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, colorTex)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, width, height)
            texParams(GLES30.GL_LINEAR)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTex)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_DEPTH_COMPONENT24, width, height)
            texParams(GLES30.GL_NEAREST)
            GLES30.glGenFramebuffers(1, ids, 0); outFbo = ids[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, colorTex, 0)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, depthTex, 0)
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) throw IllegalStateException("blur target")
            // 4x anti-aliased drawing buffer (smooth edges); if the phone can't, draw straight into the picture
            val max = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_SAMPLES, max, 0)
            val samples = minOf(4, max[0])
            if (samples > 1) {
                GLES30.glGenRenderbuffers(2, ids, 0); msColor = ids[0]; msDepth = ids[1]
                GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, msColor)
                GLES30.glRenderbufferStorageMultisample(GLES30.GL_RENDERBUFFER, samples, GLES30.GL_RGBA8, width, height)
                GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, msDepth)
                GLES30.glRenderbufferStorageMultisample(GLES30.GL_RENDERBUFFER, samples, GLES30.GL_DEPTH_COMPONENT24, width, height)
                GLES30.glGenFramebuffers(1, ids, 0); msFbo = ids[0]
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, msFbo)
                GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, msColor)
                GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, msDepth)
                if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                    GLES30.glDeleteFramebuffers(1, intArrayOf(msFbo), 0); GLES30.glDeleteRenderbuffers(2, intArrayOf(msColor, msDepth), 0)
                    msFbo = 0; msColor = 0; msDepth = 0
                }
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            w = width; h = height; havePrev = false
            return true
        } catch (_: Exception) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            release(); ok = false      // this phone can't: draw without blur from now on
            return false
        }
    }

    private fun texParams(filter: Int) {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun release() {
        if (outFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(outFbo), 0)
        if (msFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(msFbo), 0)
        if (colorTex != 0) GLES30.glDeleteTextures(2, intArrayOf(colorTex, depthTex), 0)
        if (msColor != 0) GLES30.glDeleteRenderbuffers(2, intArrayOf(msColor, msDepth), 0)
        outFbo = 0; msFbo = 0; colorTex = 0; depthTex = 0; msColor = 0; msDepth = 0; w = 0; h = 0
    }

    /** Start drawing the 3D view off-screen. Returns false if blur can't run (then draw to the screen as usual). */
    fun begin(width: Int, height: Int): Boolean {
        if (!setup(width, height)) return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, if (msFbo != 0) msFbo else outFbo)
        GLES30.glViewport(0, 0, width, height)
        return true
    }

    /**
     * Finish: blur onto the screen (framebuffer 0). [vp] is the camera matrix the view was drawn with,
     * (cx, cy, cz) the camera position, [shutter] the share of a frame's motion that is smeared (0.5 = film look).
     */
    fun end(vp: FloatArray, cx: Float, cy: Float, cz: Float, shutter: Float, outW: Int = w, outH: Int = h) {
        if (msFbo != 0) {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, msFbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, outFbo)
            GLES30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT, GLES30.GL_NEAREST)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, outW, outH)      // outW/outH: screen size when the view was drawn smaller (laptop)
        // A jump (reset, new level, teleport) must not smear the whole screen.
        val dx = cx - prevCam[0]; val dy = cy - prevCam[1]; val dz = cz - prevCam[2]
        if (!havePrev || dx * dx + dy * dy + dz * dz > 25f) System.arraycopy(vp, 0, prevVp, 0, 16)
        Matrix.invertM(inv, 0, vp, 0)
        Matrix.multiplyMM(reproj, 0, prevVp, 0, inv, 0)
        for (i in 0..3) GLES30.glDisableVertexAttribArray(i)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST); GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, colorTex)
        GLES30.glUniform1i(uColor, 0); GLES30.glUniform1i(uDepth, 1)
        GLES30.glUniformMatrix4fv(uReproj, 1, false, reproj, 0)
        GLES30.glUniform1f(uShutter, shutter); GLES30.glUniform1f(uMaxLen, 0.06f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        System.arraycopy(vp, 0, prevVp, 0, 16)
        prevCam[0] = cx; prevCam[1] = cy; prevCam[2] = cz; havePrev = true
    }

    /** No blur: just put the picture (drawn at w x h) on the screen at outW x outH, smoothly scaled. Laptop only. */
    fun endPlain(outW: Int, outH: Int) {
        if (msFbo != 0) {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, msFbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, outFbo)
            GLES30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
        }
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, outFbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        GLES30.glBlitFramebuffer(0, 0, w, h, 0, 0, outW, outH, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, outW, outH)
        havePrev = false
    }

    /** Forget the last frame (after a reset or level change), so the next frame starts sharp. */
    fun forget() { havePrev = false }
}
