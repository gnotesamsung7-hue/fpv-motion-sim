package com.markdave.fpvsim

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

/**
 * "Engage" autopilot: a smooth 3D path (Catmull-Rom through the points, resampled to equal steps)
 * that the drone rides at a set speed. Used to fly into the Death Star tunnel from near its mouth.
 */
class AutoPilot(pts: List<FloatArray>, private val samples: Int = 1200) {
    private val px = FloatArray(samples); private val py = FloatArray(samples); private val pz = FloatArray(samples)
    val length: Float

    init {
        val n = pts.size
        val dense = 30 * (n - 1)
        val dx = FloatArray(dense + 1); val dy = FloatArray(dense + 1); val dz = FloatArray(dense + 1); val acc = FloatArray(dense + 1)
        fun p(i: Int) = pts[i.coerceIn(0, n - 1)]
        for (k in 0..dense) {
            val seg = min(k / 30, n - 2); val t = (k - seg * 30) / 30f
            val p0 = p(seg - 1); val p1 = p(seg); val p2 = p(seg + 1); val p3 = p(seg + 2)
            val t2 = t * t; val t3 = t2 * t
            for (a in 0..2) {
                val v = 0.5f * (2 * p1[a] + (-p0[a] + p2[a]) * t + (2 * p0[a] - 5 * p1[a] + 4 * p2[a] - p3[a]) * t2 + (-p0[a] + 3 * p1[a] - 3 * p2[a] + p3[a]) * t3)
                when (a) { 0 -> dx[k] = v; 1 -> dy[k] = v; else -> dz[k] = v }
            }
            if (k > 0) {
                val ex = dx[k] - dx[k - 1]; val ey = dy[k] - dy[k - 1]; val ez = dz[k] - dz[k - 1]
                acc[k] = acc[k - 1] + sqrt(ex * ex + ey * ey + ez * ez)
            }
        }
        length = acc[dense]
        var j = 0
        for (i in 0 until samples) {
            val s = length * i / (samples - 1)
            while (j < dense - 1 && acc[j + 1] < s) j++
            val f = if (acc[j + 1] > acc[j]) (s - acc[j]) / (acc[j + 1] - acc[j]) else 0f
            px[i] = dx[j] + (dx[j + 1] - dx[j]) * f; py[i] = dy[j] + (dy[j + 1] - dy[j]) * f; pz[i] = dz[j] + (dz[j + 1] - dz[j]) * f
        }
    }

    /** Position (out[0..2]) and unit direction (out[3..5]) at [dist] metres along the path. */
    fun at(dist: Float, out: FloatArray) {
        val f = (dist / length).coerceIn(0f, 1f) * (samples - 1)
        val i = f.toInt().coerceAtMost(samples - 2); val t = f - i
        out[0] = px[i] + (px[i + 1] - px[i]) * t; out[1] = py[i] + (py[i + 1] - py[i]) * t; out[2] = pz[i] + (pz[i + 1] - pz[i]) * t
        val a = (i - 2).coerceAtLeast(0); val b = (i + 3).coerceAtMost(samples - 1)
        var tx = px[b] - px[a]; var ty = py[b] - py[a]; var tz = pz[b] - pz[a]
        val l = sqrt(tx * tx + ty * ty + tz * tz).coerceAtLeast(1e-5f); tx /= l; ty /= l; tz /= l
        out[3] = tx; out[4] = ty; out[5] = tz
    }

    companion object {
        /** Heading (physics yaw) and camera pitch for a direction. */
        fun yawOf(tx: Float, tz: Float) = atan2(tx, -tz)
        fun pitchOf(ty: Float) = asin(ty.coerceIn(-1f, 1f)).coerceIn(-1.3f, 1.3f)
    }
}
