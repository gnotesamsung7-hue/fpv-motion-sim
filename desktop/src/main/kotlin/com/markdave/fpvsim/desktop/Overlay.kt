package com.markdave.fpvsim.desktop

import android.opengl.GLES30
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.lwjgl.opengl.GL11
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer

/**
 * Text, panels and the QR code, drawn with Java 2D into an image and laid over the 3D view as one texture.
 * Colours: near-black panels, cyan accent (#2DE2FF), holo green (#3DFFB0) for good news, as in the phone app.
 */
private const val GL_BGRA = 0x80E1
private const val GL_UNSIGNED_INT_8_8_8_8_REV = 0x8367

class Overlay {
    var img = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB); private set
    private var tex = 0; private var texW = 0; private var texH = 0
    private var program = 0; private var uTex = 0
    private var buf: IntBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer()
    private var qr: BufferedImage? = null

    val cyan = Color(0x2D, 0xE2, 0xFF); val green = Color(0x3D, 0xFF, 0xB0); val white = Color(0xEE, 0xF2, 0xF6)
    val dim = Color(0x9A, 0xA6, 0xB4); val panel = Color(4, 8, 16, 185); val red = Color(0xFF, 0x5A, 0x4E)

    private val vs = """#version 300 es
        out vec2 vUv;
        void main() {
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            vUv = vec2(p.x, 1.0 - p.y);
            gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
        }"""
    private val fs = """#version 300 es
        precision mediump float;
        in vec2 vUv; out vec4 outColor; uniform sampler2D uTex;
        void main() { outColor = texture(uTex, vUv); }"""

    fun initGl() {
        fun sh(t: Int, s: String): Int { val x = GLES30.glCreateShader(t); GLES30.glShaderSource(x, s); GLES30.glCompileShader(x); return x }
        program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, sh(GLES30.GL_VERTEX_SHADER, vs)); GLES30.glAttachShader(program, sh(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(program)
        uTex = GLES30.glGetUniformLocation(program, "uTex")
    }

    /** Start a new picture of the given size; draw on the returned graphics, then call [upload]. */
    fun begin(w: Int, h: Int): Graphics2D {
        if (img.width != w || img.height != h) img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.composite = java.awt.AlphaComposite.Clear; g.fillRect(0, 0, w, h); g.composite = java.awt.AlphaComposite.SrcOver
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        return g
    }

    fun upload() {
        val w = img.width; val h = img.height
        // Hand the image's own ARGB ints to OpenGL as BGRA (no per-pixel loop, no new arrays: those caused
        // garbage-collection hitches every few frames at full-screen size)
        val px = (img.raster.dataBuffer as DataBufferInt).data
        if (buf.capacity() < w * h) buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        buf.clear(); buf.put(px, 0, w * h); buf.flip()
        if (tex == 0) { val ids = IntArray(1); GLES30.glGenTextures(1, ids, 0); tex = ids[0] }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        if (texW != w || texH != h) {
            GL11.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, buf)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            texW = w; texH = h
        } else GL11.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, buf)
    }

    /** Lay the last uploaded picture over the screen. */
    fun draw(w: Int, h: Int) {
        if (tex == 0) return
        GLES30.glViewport(0, 0, w, h)
        for (i in 0..3) GLES30.glDisableVertexAttribArray(i)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(uTex, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisable(GLES30.GL_BLEND); GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    // ---------------------------------------------------------------- drawing helpers
    fun font(size: Float, bold: Boolean = false, mono: Boolean = false) =
        Font(if (mono) Font.MONOSPACED else Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, 1).deriveFont(size)

    fun panel(g: Graphics2D, x: Int, y: Int, w: Int, h: Int, edge: Color? = cyan) {
        g.color = panel; g.fillRoundRect(x, y, w, h, 14, 14)
        if (edge != null) { g.color = Color(edge.red, edge.green, edge.blue, 150); g.stroke = BasicStroke(1.5f); g.drawRoundRect(x, y, w, h, 14, 14) }
    }

    fun text(g: Graphics2D, s: String, x: Int, y: Int, c: Color = white, f: Font? = null) {
        if (f != null) g.font = f
        g.color = Color(0, 0, 0, 160); g.drawString(s, x + 1, y + 1)
        g.color = c; g.drawString(s, x, y)
    }

    /** QR code for [url] on a white tile (scannable on any background), cached. */
    fun qr(url: String, size: Int): BufferedImage {
        qr?.let { if (it.width == size) return it }
        val m = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
        val im = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until size) for (x in 0 until size) im.setRGB(x, y, if (m.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        qr = im
        return im
    }
}
