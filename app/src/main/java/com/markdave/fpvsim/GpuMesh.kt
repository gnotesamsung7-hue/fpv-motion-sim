package com.markdave.fpvsim

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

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
