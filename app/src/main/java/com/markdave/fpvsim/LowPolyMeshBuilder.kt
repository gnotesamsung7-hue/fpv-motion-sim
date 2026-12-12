package com.markdave.fpvsim

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Builds flat-shaded low-poly geometry. Each vertex = position(3) + face normal(3) + color(3) + emissive(1).
 * Face normals are computed per triangle, so every face is one flat color. Culling is off and the
 * fragment shader flips back-facing normals, so triangle winding does not matter.
 *
 * Primitives go through a simple transform stack: at(x, y, z, yawDeg, scale) { ... }.
 */
class LowPolyMeshBuilder {
    companion object { const val FLOATS_PER_VERTEX = 10 }

    private var data = FloatArray(30_000)
    private var size = 0

    // Current transform: origin, yaw rotation (cos/sin), uniform scale.
    private var ox = 0f; private var oy = 0f; private var oz = 0f
    private var rc = 1f; private var rs = 0f; private var sc = 1f
    private var yawDeg = 0f

    val vertexCount get() = size / FLOATS_PER_VERTEX
    fun toArray(): FloatArray = data.copyOf(size)

    inline fun at(x: Float, y: Float, z: Float, yaw: Float = 0f, scale: Float = 1f, block: () -> Unit) {
        val saved = push(x, y, z, yaw, scale)
        block()
        pop(saved)
    }

    fun push(x: Float, y: Float, z: Float, yaw: Float, scale: Float): FloatArray {
        val saved = floatArrayOf(ox, oy, oz, yawDeg, sc)
        val wx = ox + sc * (rc * x + rs * z)
        val wy = oy + sc * y
        val wz = oz + sc * (-rs * x + rc * z)
        ox = wx; oy = wy; oz = wz
        yawDeg += yaw; sc *= scale
        val r = Math.toRadians(yawDeg.toDouble())
        rc = cos(r).toFloat(); rs = sin(r).toFloat()
        return saved
    }

    fun pop(s: FloatArray) {
        ox = s[0]; oy = s[1]; oz = s[2]; yawDeg = s[3]; sc = s[4]
        val r = Math.toRadians(yawDeg.toDouble())
        rc = cos(r).toFloat(); rs = sin(r).toFloat()
    }

    private val t = FloatArray(9)

    private fun xf(i: Int, x: Float, y: Float, z: Float) {
        t[i] = ox + sc * (rc * x + rs * z)
        t[i + 1] = oy + sc * y
        t[i + 2] = oz + sc * (-rs * x + rc * z)
    }

    private fun ensure(extra: Int) {
        if (size + extra > data.size) data = data.copyOf(maxOf(data.size * 2, size + extra))
    }

    /** One triangle in local coordinates. */
    fun tri(
        ax: Float, ay: Float, az: Float,
        bx: Float, by: Float, bz: Float,
        cx: Float, cy: Float, cz: Float,
        color: Int, emit: Float = 0f,
    ) {
        xf(0, ax, ay, az); xf(3, bx, by, bz); xf(6, cx, cy, cz)
        val ux = t[3] - t[0]; val uy = t[4] - t[1]; val uz = t[5] - t[2]
        val vx = t[6] - t[0]; val vy = t[7] - t[1]; val vz = t[8] - t[2]
        var nx = uy * vz - uz * vy
        var ny = uz * vx - ux * vz
        var nz = ux * vy - uy * vx
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-9f) return
        nx /= len; ny /= len; nz /= len
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        ensure(30)
        for (k in 0 until 3) {
            data[size++] = t[k * 3]; data[size++] = t[k * 3 + 1]; data[size++] = t[k * 3 + 2]
            data[size++] = nx; data[size++] = ny; data[size++] = nz
            data[size++] = r; data[size++] = g; data[size++] = b
            data[size++] = emit
        }
    }

    fun quad(
        ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float,
        cx: Float, cy: Float, cz: Float, dx: Float, dy: Float, dz: Float,
        color: Int, emit: Float = 0f,
    ) {
        tri(ax, ay, az, bx, by, bz, cx, cy, cz, color, emit)
        tri(ax, ay, az, cx, cy, cz, dx, dy, dz, color, emit)
    }

    /** Axis-aligned (in local frame) box from min to max corner. */
    fun boxMinMax(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, color: Int, emit: Float = 0f) {
        quad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, color, emit) // front
        quad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, color, emit) // back
        quad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, color, emit) // left
        quad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, color, emit) // right
        quad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, color, emit) // top
        quad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, color, emit) // bottom
    }

    /** Box standing on (cx, y, cz), size sx * sy * sz. */
    fun box(cx: Float, y: Float, cz: Float, sx: Float, sy: Float, sz: Float, color: Int, emit: Float = 0f) =
        boxMinMax(cx - sx / 2, y, cz - sz / 2, cx + sx / 2, y + sy, cz + sz / 2, color, emit)

    /** n-sided prism / cylinder / cone (topRadius = 0) / frustum, standing on (cx, y, cz). */
    fun prism(
        cx: Float, y: Float, cz: Float, radius: Float, height: Float, sides: Int, color: Int,
        topRadius: Float = radius, emit: Float = 0f, capColor: Int = color,
    ) {
        val y1 = y + height
        for (i in 0 until sides) {
            val a0 = 2.0 * PI * i / sides; val a1 = 2.0 * PI * (i + 1) / sides
            val c0 = cos(a0).toFloat(); val s0 = sin(a0).toFloat()
            val c1 = cos(a1).toFloat(); val s1 = sin(a1).toFloat()
            val bx0 = cx + c0 * radius; val bz0 = cz + s0 * radius
            val bx1 = cx + c1 * radius; val bz1 = cz + s1 * radius
            if (topRadius > 0f) {
                quad(bx0, y, bz0, bx1, y, bz1, cx + c1 * topRadius, y1, cz + s1 * topRadius,
                    cx + c0 * topRadius, y1, cz + s0 * topRadius, color, emit)
                tri(cx, y1, cz, cx + c0 * topRadius, y1, cz + s0 * topRadius,
                    cx + c1 * topRadius, y1, cz + s1 * topRadius, capColor, emit)
            } else {
                tri(bx0, y, bz0, bx1, y, bz1, cx, y1, cz, color, emit)
            }
            tri(cx, y, cz, bx1, y, bz1, bx0, y, bz0, capColor, emit)
        }
    }

    /** Low-poly sphere centered at (cx, cy, cz). */
    fun sphere(cx: Float, cy: Float, cz: Float, r: Float, color: Int, emit: Float = 0f, seg: Int = 6, rings: Int = 4) {
        fun p(i: Int, j: Int): FloatArray {
            val th = PI * j / rings; val ph = 2 * PI * i / seg
            return floatArrayOf(
                cx + r * (sin(th) * cos(ph)).toFloat(),
                cy + r * cos(th).toFloat(),
                cz + r * (sin(th) * sin(ph)).toFloat(),
            )
        }
        for (j in 0 until rings) for (i in 0 until seg) {
            val a = p(i, j); val b = p(i + 1, j); val c = p(i + 1, j + 1); val d = p(i, j + 1)
            if (j != 0) tri(a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2], color, emit)
            if (j != rings - 1) tri(a[0], a[1], a[2], c[0], c[1], c[2], d[0], d[1], d[2], color, emit)
        }
    }

    /** Flat ground rectangle at height y. */
    fun ground(x0: Float, z0: Float, x1: Float, z1: Float, y: Float, color: Int, emit: Float = 0f) =
        quad(x0, y, z1, x1, y, z1, x1, y, z0, x0, y, z0, color, emit)

    /** Faceted terrain patch with gentle random height, for hills around a scene. */
    fun hills(x0: Float, z0: Float, x1: Float, z1: Float, cells: Int, maxH: Float, color: Int, color2: Int, seed: Int) {
        val rnd = java.util.Random(seed.toLong())
        val h = Array(cells + 1) { FloatArray(cells + 1) { rnd.nextFloat() * maxH } }
        val dx = (x1 - x0) / cells; val dz = (z1 - z0) / cells
        for (i in 0 until cells) for (j in 0 until cells) {
            val ax = x0 + i * dx; val az = z0 + j * dz
            val col = if ((i + j) % 2 == 0) color else color2
            tri(ax, h[i][j], az, ax + dx, h[i + 1][j], az, ax + dx, h[i + 1][j + 1], az + dz, col)
            tri(ax, h[i][j], az, ax + dx, h[i + 1][j + 1], az + dz, ax, h[i][j + 1], az + dz, col)
        }
    }

    // ---------- Props ----------

    /** Standing person facing -Z (local). height ~1.75. */
    fun person(x: Float, z: Float, yaw: Float, shirt: Int, pants: Int = 0x2A2F3A, skin: Int = 0xE0B08A, y: Float = 0f, seated: Boolean = false) {
        at(x, y, z, yaw) {
            if (seated) {
                box(0f, 0.45f, 0f, 0.38f, 0.12f, 0.45f, pants)          // thighs
                box(0f, 0.55f, 0.1f, 0.4f, 0.6f, 0.24f, shirt)           // torso
                box(0f, 1.18f, 0.1f, 0.22f, 0.24f, 0.22f, skin)          // head
            } else {
                box(-0.1f, 0f, 0f, 0.14f, 0.85f, 0.16f, pants)
                box(0.1f, 0f, 0f, 0.14f, 0.85f, 0.16f, pants)
                box(0f, 0.85f, 0f, 0.42f, 0.6f, 0.24f, shirt)
                box(-0.27f, 0.9f, 0f, 0.1f, 0.55f, 0.12f, shirt)
                box(0.27f, 0.9f, 0f, 0.1f, 0.55f, 0.12f, shirt)
                box(0f, 1.47f, 0f, 0.24f, 0.26f, 0.24f, skin)
            }
        }
    }

    /** Bride: long dress (cone) + veil. */
    fun bride(x: Float, z: Float, yaw: Float) {
        at(x, 0f, z, yaw) {
            prism(0f, 0f, 0f, 0.55f, 1.05f, 7, 0xFAF7F2, topRadius = 0.18f)
            box(0f, 1.05f, 0f, 0.36f, 0.42f, 0.22f, 0xFAF7F2)
            box(0f, 1.47f, 0f, 0.24f, 0.26f, 0.24f, 0xE0B08A)
            box(0f, 1.3f, 0.1f, 0.4f, 0.48f, 0.08f, 0xFFFFFF)
            sphere(-0.15f, 1.1f, -0.2f, 0.12f, 0xF06A8C)                // bouquet
        }
    }

    /** Low-poly car facing -Z, length ~4.2, with emissive head/tail lights. */
    fun car(body: Int, accent: Int = 0x1A1A1A) {
        box(0f, 0.25f, 0f, 1.8f, 0.55f, 4.2f, body)
        quad(-0.75f, 0.8f, -0.6f, 0.75f, 0.8f, -0.6f, 0.65f, 1.2f, 0.3f, -0.65f, 1.2f, 0.3f, 0x223040) // windshield
        box(0f, 0.8f, 0.85f, 1.3f, 0.4f, 1.1f, body)
        box(0f, 0.8f, 0.3f, 1.3f, 0.4f, 0.1f, 0x223040)
        for (sx in floatArrayOf(-0.85f, 0.85f)) for (sz in floatArrayOf(-1.35f, 1.35f)) {
            box(sx, 0f, sz, 0.25f, 0.6f, 0.65f, accent)
        }
        box(-0.6f, 0.45f, -2.11f, 0.4f, 0.16f, 0.04f, 0xFFF6D0, emit = 1f)   // headlights
        box(0.6f, 0.45f, -2.11f, 0.4f, 0.16f, 0.04f, 0xFFF6D0, emit = 1f)
        box(-0.6f, 0.5f, 2.11f, 0.45f, 0.12f, 0.04f, 0xFF2020, emit = 1f)    // taillights
        box(0.6f, 0.5f, 2.11f, 0.45f, 0.12f, 0.04f, 0xFF2020, emit = 1f)
        box(0f, 0.85f, 1.95f, 1.6f, 0.06f, 0.25f, accent)                     // spoiler
    }

    /** Box truck facing -Z, ~7 m long. */
    fun truck(color: Int) {
        box(0f, 0.4f, -2.6f, 2.3f, 1.9f, 1.8f, 0xD8D8D8)
        box(0f, 0.4f, 1.0f, 2.4f, 2.8f, 5.2f, color)
        for (sz in floatArrayOf(-2.6f, 0f, 2.6f)) for (sx in floatArrayOf(-1.1f, 1.1f)) box(sx, 0f, sz, 0.3f, 0.8f, 0.8f, 0x161616)
        box(0f, 1.4f, -3.52f, 2.0f, 0.7f, 0.04f, 0x223040)
    }

    fun tree(x: Float, z: Float, h: Float, leaf: Int = 0x3E8E41, trunk: Int = 0x6B4A2E) {
        prism(x, 0f, z, 0.18f * h / 5f + 0.08f, h * 0.35f, 5, trunk)
        prism(x, h * 0.3f, z, h * 0.28f, h * 0.45f, 6, leaf, topRadius = 0f)
        prism(x, h * 0.55f, z, h * 0.2f, h * 0.45f, 6, leaf, topRadius = 0f)
    }

    fun palm(x: Float, z: Float, h: Float, lean: Float) {
        val segs = 6
        for (i in 0 until segs) {
            val f = i.toFloat() / segs
            prism(x + lean * f * f, h * f, z, 0.2f - 0.08f * f, h / segs + 0.02f, 5, if (i % 2 == 0) 0x8B6A45 else 0x7A5C3A)
        }
        val tx = x + lean; val ty = h
        for (k in 0 until 7) {
            val a = 2 * PI * k / 7
            val ex = tx + (cos(a) * 2.2).toFloat(); val ez = z + (sin(a) * 2.2).toFloat()
            val sx = (-sin(a) * 0.35).toFloat(); val sz = (cos(a) * 0.35).toFloat()
            tri(tx, ty, z, ex + sx, ty - 0.9f, ez + sz, ex - sx, ty - 0.9f, ez - sz, if (k % 2 == 0) 0x2F8F3F else 0x3BA34A)
        }
    }

    /** Chair facing -Z (local). */
    fun chair(x: Float, z: Float, yaw: Float, color: Int = 0xFFFFFF) {
        at(x, 0f, z, yaw) {
            for (sx in floatArrayOf(-0.2f, 0.2f)) for (sz in floatArrayOf(-0.2f, 0.2f)) box(sx, 0f, sz, 0.05f, 0.45f, 0.05f, color)
            box(0f, 0.45f, 0f, 0.48f, 0.05f, 0.48f, color)
            box(0f, 0.5f, 0.22f, 0.48f, 0.5f, 0.05f, color)
        }
    }

    /** Racing gate: square frame of size w*h with bar thickness, standing on y, facing Z. */
    fun gateFrame(cx: Float, y: Float, cz: Float, w: Float, h: Float, bar: Float, color: Int, emit: Float) {
        box(cx - w / 2 - bar / 2, y, cz, bar, h + bar, bar, color, emit)
        box(cx + w / 2 + bar / 2, y, cz, bar, h + bar, bar, color, emit)
        box(cx, y + h, cz, w + bar * 2, bar, bar, color, emit)
        if (y > 0.01f) box(cx, y - bar, cz, w + bar * 2, bar, bar, color, emit)
    }

    /** Flat emissive ring on the ground plane (y), inner radius r0, outer r1. */
    fun flatRing(r0: Float, r1: Float, color: Int, y: Float = 0f, segs: Int = 64, emit: Float = 1f) {
        for (i in 0 until segs) {
            val a0 = 2.0 * PI * i / segs; val a1 = 2.0 * PI * (i + 1) / segs
            val c0 = cos(a0).toFloat(); val s0 = sin(a0).toFloat(); val c1 = cos(a1).toFloat(); val s1 = sin(a1).toFloat()
            quad(c0 * r0, y, s0 * r0, c1 * r0, y, s1 * r0, c1 * r1, y, s1 * r1, c0 * r1, y, s0 * r1, color, emit)
        }
    }

    /** Small quad-rotor model (for the co-op friend's drone), centered at origin. */
    fun droneModel(color: Int) {
        at(0f, 0f, 0f, 45f) { box(0f, -0.02f, 0f, 0.36f, 0.04f, 0.05f, 0x222222) }
        at(0f, 0f, 0f, -45f) { box(0f, -0.02f, 0f, 0.36f, 0.04f, 0.05f, 0x222222) }
        box(0f, -0.04f, 0f, 0.12f, 0.08f, 0.16f, color)
        for (sx in floatArrayOf(-0.13f, 0.13f)) for (sz in floatArrayOf(-0.13f, 0.13f)) {
            prism(sx, 0.0f, sz, 0.08f, 0.02f, 6, color, emit = 0.6f)
        }
    }
}
