package android.opengl

import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL30
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.FloatBuffer

/**
 * Desktop stand-in for Android's GLES30, on top of LWJGL's desktop OpenGL 3.3 (core profile).
 * Only what the shared drawing code uses (MotionBlur.kt and the desktop renderer). Shaders written as
 * "#version 300 es" are compiled as "#version 330 core", which accepts the same code.
 */
@Suppress("UNUSED_PARAMETER")   // same parameters as Android's GLES30, some not needed on desktop
object GLES30 {
    const val GL_TRIANGLES = 0x0004; const val GL_LINES = 0x0001
    const val GL_ARRAY_BUFFER = 0x8892; const val GL_STATIC_DRAW = 0x88E4; const val GL_FLOAT = 0x1406
    const val GL_COLOR_BUFFER_BIT = 0x4000; const val GL_DEPTH_BUFFER_BIT = 0x0100
    const val GL_DEPTH_TEST = 0x0B71; const val GL_CULL_FACE = 0x0B44; const val GL_BLEND = 0x0BE2
    const val GL_SRC_ALPHA = 0x0302; const val GL_ONE = 1; const val GL_ONE_MINUS_SRC_ALPHA = 0x0303
    const val GL_VERTEX_SHADER = 0x8B31; const val GL_FRAGMENT_SHADER = 0x8B30; const val GL_COMPILE_STATUS = 0x8B81; const val GL_LINK_STATUS = 0x8B82
    const val GL_TEXTURE_2D = 0x0DE1; const val GL_RGBA8 = 0x8058; const val GL_RGBA = 0x1908; const val GL_UNSIGNED_BYTE = 0x1401; const val GL_BYTE = 0x1400
    const val GL_DEPTH_COMPONENT24 = 0x81A6; const val GL_DEPTH_COMPONENT = 0x1902; const val GL_UNSIGNED_INT = 0x1405
    const val GL_LINEAR = 0x2601; const val GL_NEAREST = 0x2600
    const val GL_TEXTURE_MIN_FILTER = 0x2801; const val GL_TEXTURE_MAG_FILTER = 0x2800
    const val GL_TEXTURE_WRAP_S = 0x2802; const val GL_TEXTURE_WRAP_T = 0x2803; const val GL_CLAMP_TO_EDGE = 0x812F
    const val GL_FRAMEBUFFER = 0x8D40; const val GL_READ_FRAMEBUFFER = 0x8CA8; const val GL_DRAW_FRAMEBUFFER = 0x8CA9
    const val GL_COLOR_ATTACHMENT0 = 0x8CE0; const val GL_DEPTH_ATTACHMENT = 0x8D00; const val GL_FRAMEBUFFER_COMPLETE = 0x8CD5
    const val GL_RENDERBUFFER = 0x8D41; const val GL_MAX_SAMPLES = 0x8D57
    const val GL_TEXTURE0 = 0x84C0; const val GL_TEXTURE1 = 0x84C1

    fun glGenBuffers(n: Int, ids: IntArray, off: Int) { for (i in 0 until n) ids[off + i] = GL15.glGenBuffers() }
    fun glBindBuffer(target: Int, id: Int) = GL15.glBindBuffer(target, id)
    fun glBufferData(target: Int, size: Int, data: Buffer, usage: Int) = when (data) {
        is java.nio.ByteBuffer -> GL15.glBufferData(target, data, usage)
        else -> GL15.glBufferData(target, data as FloatBuffer, usage)
    }
    fun glDeleteBuffers(n: Int, ids: IntArray, off: Int) { for (i in 0 until n) GL15.glDeleteBuffers(ids[off + i]) }
    fun glVertexAttribPointer(i: Int, size: Int, type: Int, norm: Boolean, stride: Int, offset: Int) =
        GL20.glVertexAttribPointer(i, size, type, norm, stride, offset.toLong())
    fun glEnableVertexAttribArray(i: Int) = GL20.glEnableVertexAttribArray(i)
    fun glDisableVertexAttribArray(i: Int) = GL20.glDisableVertexAttribArray(i)
    fun glDrawArrays(mode: Int, first: Int, count: Int) = GL11.glDrawArrays(mode, first, count)

    fun glCreateShader(type: Int) = GL20.glCreateShader(type)
    fun glShaderSource(s: Int, src: String) = GL20.glShaderSource(s, src.replaceFirst("#version 300 es", "#version 330 core"))
    fun glCompileShader(s: Int) = GL20.glCompileShader(s)
    fun glGetShaderiv(s: Int, pname: Int, out: IntArray, off: Int) { out[off] = GL20.glGetShaderi(s, pname) }
    fun glGetShaderInfoLog(s: Int): String = GL20.glGetShaderInfoLog(s)
    fun glCreateProgram() = GL20.glCreateProgram()
    fun glAttachShader(p: Int, s: Int) = GL20.glAttachShader(p, s)
    fun glLinkProgram(p: Int) = GL20.glLinkProgram(p)
    fun glGetUniformLocation(p: Int, name: String) = GL20.glGetUniformLocation(p, name)
    fun glUseProgram(p: Int) = GL20.glUseProgram(p)
    fun glUniform1f(l: Int, v: Float) = GL20.glUniform1f(l, v)
    fun glUniform1i(l: Int, v: Int) = GL20.glUniform1i(l, v)
    fun glUniform3f(l: Int, a: Float, b: Float, c: Float) = GL20.glUniform3f(l, a, b, c)
    fun glUniformMatrix4fv(l: Int, count: Int, transpose: Boolean, m: FloatArray, off: Int) =
        GL20.glUniformMatrix4fv(l, transpose, if (off == 0 && m.size == 16 * count) m else m.copyOfRange(off, off + 16 * count))

    fun glClearColor(r: Float, g: Float, b: Float, a: Float) = GL11.glClearColor(r, g, b, a)
    fun glClear(mask: Int) = GL11.glClear(mask)
    fun glViewport(x: Int, y: Int, w: Int, h: Int) = GL11.glViewport(x, y, w, h)
    fun glEnable(cap: Int) = GL11.glEnable(cap)
    fun glDisable(cap: Int) = GL11.glDisable(cap)
    fun glDepthMask(on: Boolean) = GL11.glDepthMask(on)
    fun glBlendFunc(s: Int, d: Int) = GL11.glBlendFunc(s, d)
    fun glGetIntegerv(pname: Int, out: IntArray, off: Int) { out[off] = GL11.glGetInteger(pname) }

    fun glGenTextures(n: Int, ids: IntArray, off: Int) { for (i in 0 until n) ids[off + i] = GL11.glGenTextures() }
    fun glBindTexture(target: Int, id: Int) = GL11.glBindTexture(target, id)
    fun glDeleteTextures(n: Int, ids: IntArray, off: Int) { for (i in 0 until n) GL11.glDeleteTextures(ids[off + i]) }
    fun glActiveTexture(unit: Int) = GL13.glActiveTexture(unit)
    fun glTexParameteri(target: Int, pname: Int, v: Int) = GL11.glTexParameteri(target, pname, v)
    /** GL 3.3 has no texture storage call: make the same texture with glTexImage2D. */
    fun glTexStorage2D(target: Int, levels: Int, internal: Int, w: Int, h: Int) {
        val (format, type) = if (internal == GL_DEPTH_COMPONENT24) GL_DEPTH_COMPONENT to GL_UNSIGNED_INT else GL_RGBA to GL_UNSIGNED_BYTE
        GL11.glTexImage2D(target, 0, internal, w, h, 0, format, type, null as ByteBuffer?)
    }

    fun glGenFramebuffers(n: Int, ids: IntArray, off: Int) { for (i in 0 until n) ids[off + i] = GL30.glGenFramebuffers() }
    fun glBindFramebuffer(target: Int, id: Int) = GL30.glBindFramebuffer(target, id)
    fun glDeleteFramebuffers(n: Int, ids: IntArray, off: Int) { for (i in 0 until n) GL30.glDeleteFramebuffers(ids[off + i]) }
    fun glFramebufferTexture2D(t: Int, att: Int, texTarget: Int, tex: Int, level: Int) = GL30.glFramebufferTexture2D(t, att, texTarget, tex, level)
    fun glCheckFramebufferStatus(t: Int) = GL30.glCheckFramebufferStatus(t)
    fun glGenRenderbuffers(n: Int, ids: IntArray, off: Int) { for (i in 0 until n) ids[off + i] = GL30.glGenRenderbuffers() }
    fun glBindRenderbuffer(t: Int, id: Int) = GL30.glBindRenderbuffer(t, id)
    fun glDeleteRenderbuffers(n: Int, ids: IntArray, off: Int) { for (i in 0 until n) GL30.glDeleteRenderbuffers(ids[off + i]) }
    fun glRenderbufferStorageMultisample(t: Int, samples: Int, internal: Int, w: Int, h: Int) = GL30.glRenderbufferStorageMultisample(t, samples, internal, w, h)
    fun glFramebufferRenderbuffer(t: Int, att: Int, rbTarget: Int, rb: Int) = GL30.glFramebufferRenderbuffer(t, att, rbTarget, rb)
    fun glBlitFramebuffer(x0: Int, y0: Int, x1: Int, y1: Int, dx0: Int, dy0: Int, dx1: Int, dy1: Int, mask: Int, filter: Int) =
        GL30.glBlitFramebuffer(x0, y0, x1, y1, dx0, dy0, dx1, dy1, mask, filter)
}
