package android.opengl

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Desktop stand-in for android.opengl.Matrix: 4x4 column-major float matrices, same calls and results. */
object Matrix {
    fun setIdentityM(m: FloatArray, o: Int) { for (i in 0 until 16) m[o + i] = if (i % 5 == 0) 1f else 0f }

    fun multiplyMM(r: FloatArray, ro: Int, a: FloatArray, ao: Int, b: FloatArray, bo: Int) {
        val t = FloatArray(16)
        for (c in 0 until 4) for (row in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[ao + k * 4 + row] * b[bo + c * 4 + k]
            t[c * 4 + row] = s
        }
        System.arraycopy(t, 0, r, ro, 16)
    }

    fun translateM(m: FloatArray, o: Int, x: Float, y: Float, z: Float) {
        for (i in 0 until 4) m[o + 12 + i] += m[o + i] * x + m[o + 4 + i] * y + m[o + 8 + i] * z
    }

    fun scaleM(m: FloatArray, o: Int, x: Float, y: Float, z: Float) {
        for (i in 0 until 4) { m[o + i] *= x; m[o + 4 + i] *= y; m[o + 8 + i] *= z }
    }

    /** Rotate m by [deg] degrees about (x, y, z): m = m * R. */
    fun rotateM(m: FloatArray, o: Int, deg: Float, x: Float, y: Float, z: Float) {
        val r = FloatArray(16); setRotateM(r, 0, deg, x, y, z)
        multiplyMM(m, o, m.copyOfRange(o, o + 16), 0, r, 0)
    }

    fun setRotateM(r: FloatArray, o: Int, deg: Float, x0: Float, y0: Float, z0: Float) {
        val a = (deg * PI / 180.0).toFloat(); val s = sin(a); val c = cos(a)
        val len = sqrt(x0 * x0 + y0 * y0 + z0 * z0); val x = x0 / len; val y = y0 / len; val z = z0 / len
        val nc = 1f - c
        r[o] = x * x * nc + c; r[o + 1] = y * x * nc + z * s; r[o + 2] = x * z * nc - y * s; r[o + 3] = 0f
        r[o + 4] = x * y * nc - z * s; r[o + 5] = y * y * nc + c; r[o + 6] = y * z * nc + x * s; r[o + 7] = 0f
        r[o + 8] = x * z * nc + y * s; r[o + 9] = y * z * nc - x * s; r[o + 10] = z * z * nc + c; r[o + 11] = 0f
        r[o + 12] = 0f; r[o + 13] = 0f; r[o + 14] = 0f; r[o + 15] = 1f
    }

    fun perspectiveM(m: FloatArray, o: Int, fovy: Float, aspect: Float, near: Float, far: Float) {
        val f = 1f / tan(fovy * (PI / 360.0)).toFloat(); val rangeReciprocal = 1f / (near - far)
        for (i in 0 until 16) m[o + i] = 0f
        m[o] = f / aspect; m[o + 5] = f
        m[o + 10] = (far + near) * rangeReciprocal; m[o + 11] = -1f
        m[o + 14] = 2f * far * near * rangeReciprocal
    }

    fun setLookAtM(m: FloatArray, o: Int, ex: Float, ey: Float, ez: Float, cx: Float, cy: Float, cz: Float, ux: Float, uy: Float, uz: Float) {
        var fx = cx - ex; var fy = cy - ey; var fz = cz - ez
        val rlf = 1f / sqrt(fx * fx + fy * fy + fz * fz); fx *= rlf; fy *= rlf; fz *= rlf
        var sx = fy * uz - fz * uy; var sy = fz * ux - fx * uz; var sz = fx * uy - fy * ux
        val rls = 1f / sqrt(sx * sx + sy * sy + sz * sz); sx *= rls; sy *= rls; sz *= rls
        val vx = sy * fz - sz * fy; val vy = sz * fx - sx * fz; val vz = sx * fy - sy * fx
        m[o] = sx; m[o + 1] = vx; m[o + 2] = -fx; m[o + 3] = 0f
        m[o + 4] = sy; m[o + 5] = vy; m[o + 6] = -fy; m[o + 7] = 0f
        m[o + 8] = sz; m[o + 9] = vz; m[o + 10] = -fz; m[o + 11] = 0f
        m[o + 12] = 0f; m[o + 13] = 0f; m[o + 14] = 0f; m[o + 15] = 1f
        translateM(m, o, -ex, -ey, -ez)
    }

    /** Inverse of a 4x4 (cofactors); returns false if it has none. */
    fun invertM(inv: FloatArray, io: Int, m: FloatArray, mo: Int): Boolean {
        val a = FloatArray(16) { m[mo + it] }; val r = FloatArray(16)
        r[0] = a[5] * a[10] * a[15] - a[5] * a[11] * a[14] - a[9] * a[6] * a[15] + a[9] * a[7] * a[14] + a[13] * a[6] * a[11] - a[13] * a[7] * a[10]
        r[4] = -a[4] * a[10] * a[15] + a[4] * a[11] * a[14] + a[8] * a[6] * a[15] - a[8] * a[7] * a[14] - a[12] * a[6] * a[11] + a[12] * a[7] * a[10]
        r[8] = a[4] * a[9] * a[15] - a[4] * a[11] * a[13] - a[8] * a[5] * a[15] + a[8] * a[7] * a[13] + a[12] * a[5] * a[11] - a[12] * a[7] * a[9]
        r[12] = -a[4] * a[9] * a[14] + a[4] * a[10] * a[13] + a[8] * a[5] * a[14] - a[8] * a[6] * a[13] - a[12] * a[5] * a[10] + a[12] * a[6] * a[9]
        r[1] = -a[1] * a[10] * a[15] + a[1] * a[11] * a[14] + a[9] * a[2] * a[15] - a[9] * a[3] * a[14] - a[13] * a[2] * a[11] + a[13] * a[3] * a[10]
        r[5] = a[0] * a[10] * a[15] - a[0] * a[11] * a[14] - a[8] * a[2] * a[15] + a[8] * a[3] * a[14] + a[12] * a[2] * a[11] - a[12] * a[3] * a[10]
        r[9] = -a[0] * a[9] * a[15] + a[0] * a[11] * a[13] + a[8] * a[1] * a[15] - a[8] * a[3] * a[13] - a[12] * a[1] * a[11] + a[12] * a[3] * a[9]
        r[13] = a[0] * a[9] * a[14] - a[0] * a[10] * a[13] - a[8] * a[1] * a[14] + a[8] * a[2] * a[13] + a[12] * a[1] * a[10] - a[12] * a[2] * a[9]
        r[2] = a[1] * a[6] * a[15] - a[1] * a[7] * a[14] - a[5] * a[2] * a[15] + a[5] * a[3] * a[14] + a[13] * a[2] * a[7] - a[13] * a[3] * a[6]
        r[6] = -a[0] * a[6] * a[15] + a[0] * a[7] * a[14] + a[4] * a[2] * a[15] - a[4] * a[3] * a[14] - a[12] * a[2] * a[7] + a[12] * a[3] * a[6]
        r[10] = a[0] * a[5] * a[15] - a[0] * a[7] * a[13] - a[4] * a[1] * a[15] + a[4] * a[3] * a[13] + a[12] * a[1] * a[7] - a[12] * a[3] * a[5]
        r[14] = -a[0] * a[5] * a[14] + a[0] * a[6] * a[13] + a[4] * a[1] * a[14] - a[4] * a[2] * a[13] - a[12] * a[1] * a[6] + a[12] * a[2] * a[5]
        r[3] = -a[1] * a[6] * a[11] + a[1] * a[7] * a[10] + a[5] * a[2] * a[11] - a[5] * a[3] * a[10] - a[9] * a[2] * a[7] + a[9] * a[3] * a[6]
        r[7] = a[0] * a[6] * a[11] - a[0] * a[7] * a[10] - a[4] * a[2] * a[11] + a[4] * a[3] * a[10] + a[8] * a[2] * a[7] - a[8] * a[3] * a[6]
        r[11] = -a[0] * a[5] * a[11] + a[0] * a[7] * a[9] + a[4] * a[1] * a[11] - a[4] * a[3] * a[9] - a[8] * a[1] * a[7] + a[8] * a[3] * a[5]
        r[15] = a[0] * a[5] * a[10] - a[0] * a[6] * a[9] - a[4] * a[1] * a[10] + a[4] * a[2] * a[9] + a[8] * a[1] * a[6] - a[8] * a[2] * a[5]
        val det = a[0] * r[0] + a[1] * r[4] + a[2] * r[8] + a[3] * r[12]
        if (det == 0f) return false
        for (i in 0 until 16) inv[io + i] = r[i] / det
        return true
    }
}
