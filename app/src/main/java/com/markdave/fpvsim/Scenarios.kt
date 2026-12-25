package com.markdave.fpvsim

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

const val PIf = 3.1415927f

enum class Scenario(val label: String) {
    GAPS("Gaps"), CAR_CHASE("Car Chase"), WEDDING("Wedding"), REAL_ESTATE("Real Estate"),
    CONCERT("Concert"), SKATEPARK("Skatepark"), RESORT("Resort"), ARENA("Arena"),
    HOLO_GAPS("Holo Gap Run (Neo)"), HOLO_CHASE("Holo Drift Chase (Avata)"),
    QC_CIRCLE("Quezon City: Memorial Circle"),
    DEATH_STAR("Death Star (Practice)"),
}

enum class GapTier(val label: String, val clearance: Float) {
    WIDE("Wide", 1.6f), MEDIUM("Med", 1.0f), TIGHT("Tight", 0.6f),
}

/** Placement of an animated object; the renderer turns it into a model matrix. */
class Pose {
    var x = 0f; var y = 0f; var z = 0f
    var yaw = 0f       // degrees, same rotation as LowPolyMeshBuilder.at()
    var tilt = 0f      // degrees around local X, applied after yaw
    var roll = 0f      // degrees around local Z (bank), applied after tilt; + lifts the right side
    var sx = 1f; var sy = 1f; var sz = 1f
    var visible = true
}

class DynamicObject(
    val mesh: FloatArray,
    val glow: Boolean,
    val collider: Aabb?,
    val animate: (t: Float, pose: Pose, collider: Aabb?) -> Unit,
    val lines: FloatArray? = null,      // optional glowing outline (drawn as lines), e.g. the holo cars
) {
    val pose = Pose()
    fun update(t: Float) = animate(t, pose, collider)
}

enum class ChaseTime(val label: String) { DAY("Day"), GOLDEN("Golden Hour"), NIGHT("Night") }

class SceneEnv(
    val skyTop: Int, val skyHorizon: Int, val fog: Int, val fogDensity: Float,
    val sunDir: FloatArray, val sun: Int, val ambient: Int,
)

class SceneData(
    val scenario: Scenario,
    var solid: FloatArray,               // emptied by the renderer once it is on the graphics chip
    val glow: FloatArray,
    val colliders: List<Aabb>,      // static + dynamic (dynamic boxes are updated in place)
    val gaps: List<GapZone>,
    val dynamics: List<DynamicObject>,
    val spawn: FloatArray,          // x, y, z, yaw(rad)
    var env: SceneEnv,                   // var: Quezon City's time of day swaps it without rebuilding
    val floorY: Float,
    val drone: String,                    // the level's own drone key ("neo" / "avata"); you can pick another per level
    val targets: List<DynamicObject>,     // things to chase (cars); their distance shows on the OSD
    val thirdPersonDefault: Boolean,
) {
    var ceiling = 120f                  // physics ceiling (m)
    var far = 700f                      // camera far plane (m)
    var shell: StationShell? = null     // round station surface collider (Death Star)
    var engage: EngageSpot? = null      // where the ENGAGE autopilot can take over (Death Star tunnel)
    var upAt: ((Float, Float, Float, FloatArray) -> Unit)? = null   // station "down": up direction at a point (Death Star)
    var orbitGM = 0f                    // orbital physics in space around (0, 0, 0): gravity GM / r^2 (Death Star)
    var staticColliders = -1            // how many boxes at the start of `colliders` never move (physics grid)
    var lodNear = FloatArray(0)         // trees drawn near the camera (Quezon City), tiled with...
    var lodFar = FloatArray(0)          // ...the simple far trees used for tiles beyond WorldTiles.LOD_DIST
    var lodNearTris = 0; var lodFarTris = 0     // triangles per tree in each (same tree order), so tiles swap whole trees
}

/**
 * ENGAGE autopilot spot: within [radius] of (x, y, z), and outside ([outsideX] or more), the pilot can hand over;
 * the drone then flies [path]. [approach] is added first when [needsApproach] says the drone is not lined up yet.
 * Speed: [fast] m/s until x drops below [slowX], then [slow] m/s.
 */
class EngageSpot(
    val x: Float, val y: Float, val z: Float, val radius: Float, val outsideX: Float,
    val approach: FloatArray, val path: List<FloatArray>, val slowX: Float, val fast: Float, val slow: Float,
    val needsApproach: (Float, Float, Float) -> Boolean,
)

private val DAY = SceneEnv(0x4F97DD, 0xCFE6F2, 0xCFE6F2, 0.0045f, floatArrayOf(0.45f, 0.8f, 0.35f), 0xFFF2DC, 0x7A8AA6)
private val CITY_DAY = SceneEnv(0x4F97DD, 0xCFE6F2, 0xCFE6F2, 0.0018f, floatArrayOf(0.45f, 0.8f, 0.35f), 0xFFF2DC, 0x7A8AA6)   // DAY with lighter haze: see across the city
private val GOLDEN = SceneEnv(0x5D6FA8, 0xFFB476, 0xF2B07C, 0.0022f, floatArrayOf(-0.75f, 0.22f, -0.6f), 0xFFC488, 0x80687A)
private val CITY_NIGHT = SceneEnv(0x04060F, 0x1C1645, 0x110D28, 0.0040f, floatArrayOf(0.3f, 0.7f, 0.3f), 0x5866A0, 0x2E3050)   // NIGHT with thinner haze for the city
private val NIGHT = SceneEnv(0x04060F, 0x1C1645, 0x110D28, 0.0120f, floatArrayOf(0.3f, 0.7f, 0.3f), 0x5866A0, 0x2E3050)
private val NEON = SceneEnv(0x010208, 0x0B1235, 0x060A1C, 0.0100f, floatArrayOf(0.2f, 0.9f, 0.4f), 0x4A5A90, 0x262A48)
/** GabrielFPV holo look: near-black green world, neon-green edges (same colors as the portfolio site). */
private val HOLO = SceneEnv(0x010604, 0x06281A, 0x020A06, 0.0180f, floatArrayOf(0.4f, 0.8f, 0.5f), 0xC8F5DC, 0x2E5A46)
/** Deep space: black sky, almost no haze, hard white sun from the east. */
private val SPACE = SceneEnv(0x000000, 0x03050B, 0x010206, 0.00022f, floatArrayOf(0.75f, 0.4f, 0.5f), 0xFFF4E6, 0x3A3F4A)
private const val NEON_G = 0x3DFFB0
private const val NEON_FILL = 0x0D4A2E

/** Builds geometry + colliders + gaps together so they always match. */
private class Kit {
    val m = LowPolyMeshBuilder()
    val g = LowPolyMeshBuilder()
    val colliders = ArrayList<Aabb>()
    val gaps = ArrayList<GapZone>()
    val dyn = ArrayList<DynamicObject>()
    var floorY = 0f

    fun col(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
        colliders.add(Aabb(min(x0, x1), min(y0, y1), min(z0, z1), max(x0, x1), max(y0, y1), max(z0, z1)))
    }

    fun solid(cx: Float, y: Float, cz: Float, sx: Float, sy: Float, sz: Float, color: Int, emit: Float = 0f) {
        m.box(cx, y, cz, sx, sy, sz, color, emit)
        colliders.add(Aabb.of(cx, y, cz, sx, sy, sz))
    }

    fun solidMM(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, color: Int, emit: Float = 0f) {
        m.boxMinMax(min(x0, x1), min(y0, y1), min(z0, z1), max(x0, x1), max(y0, y1), max(z0, z1), color, emit)
        col(x0, y0, z0, x1, y1, z1)
    }

    fun gap(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, label: String, axis: Int): GapZone {
        val zone = GapZone(Aabb(min(x0, x1), min(y0, y1), min(z0, z1), max(x0, x1), max(y0, y1), max(z0, z1)), label, axis)
        gaps.add(zone)
        return zone
    }

    fun pillar(x: Float, z: Float, r: Float, h: Float, color: Int, sides: Int = 8, y: Float = 0f) {
        m.prism(x, y, z, r, h, sides, color)
        colliders.add(Aabb.of(x, y, z, r * 1.8f, h, r * 1.8f))
    }

    fun tree(x: Float, z: Float, h: Float, leaf: Int = 0x3E8E41) {
        m.tree(x, z, h, leaf)
        colliders.add(Aabb.of(x, 0f, z, 0.4f, h * 0.35f, 0.4f))
        colliders.add(Aabb.of(x, h * 0.3f, z, h * 0.4f, h * 0.62f, h * 0.4f))
    }

    fun palm(x: Float, z: Float, h: Float, lean: Float) {
        m.palm(x, z, h, lean)
        colliders.add(Aabb.of(x + lean * 0.5f, 0f, z, 0.4f + abs(lean), h, 0.4f))
        colliders.add(Aabb.of(x + lean, h - 0.9f, z, 3.2f, 1.0f, 3.2f))
    }

    fun dynamic(glow: Boolean = false, collider: Boolean = false, build: LowPolyMeshBuilder.() -> Unit,
                animate: (Float, Pose, Aabb?) -> Unit) {
        val b = LowPolyMeshBuilder()
        b.build()
        dyn.add(DynamicObject(b.toArray(), glow, if (collider) Aabb(0f, -99f, 0f, 0f, -98f, 0f) else null, animate))
    }

    /** Same as dynamic() for a ready-made mesh (the STL chase cars), with an optional glowing outline. */
    fun dynamicMesh(mesh: FloatArray, lines: FloatArray? = null, animate: (Float, Pose, Aabb?) -> Unit) {
        dyn.add(DynamicObject(mesh, false, Aabb(0f, -99f, 0f, 0f, -98f, 0f), animate, lines))
    }

    /** Wall along X at depth z. Openings: [from, to, bottom, top]. */
    fun wallX(z: Float, x0: Float, x1: Float, y0: Float, y1: Float, openings: List<FloatArray>, color: Int, t: Float = 0.2f) {
        var cur = x0
        for (o in openings.sortedBy { it[0] }) {
            if (o[0] > cur) solidMM(cur, y0, z - t / 2, o[0], y1, z + t / 2, color)
            if (o[2] > y0) solidMM(o[0], y0, z - t / 2, o[1], o[2], z + t / 2, color)
            if (o[3] < y1) solidMM(o[0], o[3], z - t / 2, o[1], y1, z + t / 2, color)
            cur = o[1]
        }
        if (cur < x1) solidMM(cur, y0, z - t / 2, x1, y1, z + t / 2, color)
    }

    /** Wall along Z at x. Openings: [from, to, bottom, top] in z. */
    fun wallZ(x: Float, z0: Float, z1: Float, y0: Float, y1: Float, openings: List<FloatArray>, color: Int, t: Float = 0.2f) {
        var cur = z0
        for (o in openings.sortedBy { it[0] }) {
            if (o[0] > cur) solidMM(x - t / 2, y0, cur, x + t / 2, y1, o[0], color)
            if (o[2] > y0) solidMM(x - t / 2, y0, o[0], x + t / 2, o[2], o[1], color)
            if (o[3] < y1) solidMM(x - t / 2, o[3], o[0], x + t / 2, y1, o[1], color)
            cur = o[1]
        }
        if (cur < z1) solidMM(x - t / 2, y0, cur, x + t / 2, y1, z1, color)
    }

    /** Semicircular arch in the XY plane at depth cz, standing on baseY. */
    fun arch(cx: Float, cz: Float, baseY: Float, radius: Float, band: Float, depth: Float, color: Int, segs: Int = 10, emit: Float = 0f) {
        val zf = cz + depth / 2; val zb = cz - depth / 2
        for (i in 0 until segs) {
            val a0 = PIf * i / segs; val a1 = PIf * (i + 1) / segs
            val ix0 = cx + cos(a0) * radius; val iy0 = baseY + sin(a0) * radius
            val ix1 = cx + cos(a1) * radius; val iy1 = baseY + sin(a1) * radius
            val ox0 = cx + cos(a0) * (radius + band); val oy0 = baseY + sin(a0) * (radius + band)
            val ox1 = cx + cos(a1) * (radius + band); val oy1 = baseY + sin(a1) * (radius + band)
            m.quad(ix0, iy0, zf, ox0, oy0, zf, ox1, oy1, zf, ix1, iy1, zf, color, emit)
            m.quad(ix0, iy0, zb, ix1, iy1, zb, ox1, oy1, zb, ox0, oy0, zb, color, emit)
            m.quad(ox0, oy0, zf, ox0, oy0, zb, ox1, oy1, zb, ox1, oy1, zf, color, emit)
            m.quad(ix0, iy0, zf, ix1, iy1, zf, ix1, iy1, zb, ix0, iy0, zb, color, emit)
            val mid = (a0 + a1) / 2
            val mx = cx + cos(mid) * (radius + band / 2); val my = baseY + sin(mid) * (radius + band / 2)
            val s = max(band, radius * PIf / segs * 0.9f)
            col(mx - s / 2, my - s / 2, zb, mx + s / 2, my + s / 2, zf)
        }
    }

    /** Cluster of people inside a circle, with one collider for the group. */
    fun crowd(cx: Float, cz: Float, r: Float, n: Int, seed: Int, faceYaw: Float, phones: Boolean = false) {
        val rnd = java.util.Random(seed.toLong())
        val shirts = intArrayOf(0xE84A5F, 0x2A9D8F, 0xF4A261, 0x264653, 0xE9C46A, 0x8E7DBE, 0xF1FAEE, 0x457B9D)
        repeat(n) {
            val a = rnd.nextFloat() * 2 * PIf; val d = sqrt(rnd.nextFloat()) * r
            val x = cx + cos(a) * d; val z = cz + sin(a) * d
            m.person(x, z, faceYaw + (rnd.nextFloat() - 0.5f) * 40f, shirts[rnd.nextInt(shirts.size)])
            if (phones && rnd.nextFloat() < 0.25f) m.box(x, 1.95f, z, 0.07f, 0.12f, 0.03f, 0xD8F0FF, emit = 1f)
        }
        col(cx - r - 0.3f, 0f, cz - r - 0.3f, cx + r + 0.3f, 1.8f, cz + r + 0.3f)
    }

    /** Grass ring of hills and peaks far around the playable area (visual only). */
    fun scenery(radius: Float, seed: Int, peaks: Int, rock: Int = 0x6E6A62, green: Int = 0x557F45, snow: Boolean = false) {
        val rnd = java.util.Random(seed.toLong())
        for (i in 0 until peaks) {
            val a = 2 * PIf * i / peaks + rnd.nextFloat() * 0.2f
            val r = radius + rnd.nextFloat() * radius * 0.25f
            val h = radius * (0.15f + rnd.nextFloat() * 0.25f)
            val x = cos(a) * r; val z = sin(a) * r
            val base = h * (0.9f + rnd.nextFloat() * 0.5f)
            m.prism(x, 0f, z, base, h, 7, if (i % 2 == 0) rock else green, topRadius = 0f)
            if (snow) m.prism(x, h * 0.72f, z, base * 0.28f, h * 0.29f, 7, 0xF4F7FA, topRadius = 0f)
        }
    }

    /** Neon edges of a box (12 bars) into builder [b]; (cx, cy, cz) is the box center. */
    fun bars(b: LowPolyMeshBuilder, w: Float, h: Float, d: Float, cx: Float, cy: Float, cz: Float, t: Float, color: Int) {
        for (sa in floatArrayOf(-1f, 1f)) for (sb in floatArrayOf(-1f, 1f)) {
            b.box(cx, cy + sa * h / 2 - t / 2, cz + sb * d / 2, w + t, t, t, color, 1f)
            b.box(cx + sa * w / 2, cy - h / 2 - t / 2, cz + sb * d / 2, t, h + t, t, color, 1f)
            b.box(cx + sa * w / 2, cy + sb * h / 2 - t / 2, cz, t, t, d + t, color, 1f)
        }
    }

    /** Holo block: dark green fill, thin neon core edges, soft wide glow edges. (cx, y0, cz) = bottom center. */
    fun neonBlock(cx: Float, y0: Float, cz: Float, w: Float, h: Float, d: Float, collide: Boolean = true) {
        m.box(cx, y0, cz, w, h, d, NEON_FILL)
        bars(m, w, h, d, cx, y0 + h / 2, cz, 0.05f, NEON_G)
        bars(g, w, h, d, cx, y0 + h / 2, cz, 0.2f, NEON_G)
        if (collide) colliders.add(Aabb.of(cx, y0, cz, w, h, d))
    }

    /** Neon ring in the XY plane (a ring gate), with colliders along the tube. */
    fun neonRing(cx: Float, cy: Float, cz: Float, r: Float, segs: Int = 28) {
        for (i in 0 until segs) {
            val a0 = 2 * PIf * i / segs; val a1 = 2 * PIf * (i + 1) / segs
            for ((b, t, e) in listOf(Triple(m, 0.05f, 1f), Triple(g, 0.16f, 1f))) {
                val x0 = cx + cos(a0) * r; val y0 = cy + sin(a0) * r; val x1 = cx + cos(a1) * r; val y1 = cy + sin(a1) * r
                b.quad(x0, y0 - t, cz, x1, y1 - t, cz, x1, y1 + t, cz, x0, y0 + t, cz, NEON_G, e)
                b.quad(x0 - t, y0, cz, x1 - t, y1, cz, x1 + t, y1, cz, x0 + t, y0, cz, NEON_G, e)
            }
            val mx = cx + cos((a0 + a1) / 2) * r; val my = cy + sin((a0 + a1) / 2) * r
            col(mx - 0.15f, my - 0.15f, cz - 0.1f, mx + 0.15f, my + 0.15f, cz + 0.1f)
        }
    }

    /** Emissive floor grid lines every [step] meters. */
    fun neonGrid(x0: Float, z0: Float, x1: Float, z1: Float, step: Float, color: Int) {
        var x = x0
        while (x <= x1) { m.ground(x - 0.03f, z0, x + 0.03f, z1, 0.005f, color, 0.8f); x += step }
        var z = z0
        while (z <= z1) { m.ground(x0, z - 0.03f, x1, z + 0.03f, 0.005f, color, 0.8f); z += step }
    }

    /** "Data wall": rows of glowing code-like dashes on a vertical plane facing +Z (seeded, so it never changes). */
    fun dataWall(cx: Float, cz: Float, yaw: Float, w: Float, h: Float, y0: Float, seed: Int) {
        val rnd = java.util.Random(seed.toLong())
        m.at(cx, 0f, cz, yaw) {
            m.quad(-w / 2, y0, -0.05f, w / 2, y0, -0.05f, w / 2, y0 + h, -0.05f, -w / 2, y0 + h, -0.05f, 0x020A06, 1f)
            var y = y0 + 0.6f
            while (y < y0 + h - 0.4f) {
                var x = -w / 2 + rnd.nextFloat() * 6f
                while (x < w / 2 - 2f) {
                    val len = 0.4f + rnd.nextFloat() * 2.2f
                    val bright = if (rnd.nextFloat() < 0.25f) 0x3DFFB0 else 0x1E8C5E
                    m.quad(x, y, 0f, x + len, y, 0f, x + len, y + 0.22f, 0f, x, y + 0.22f, 0f, bright, 1f)
                    x += len + 0.3f + rnd.nextFloat() * (if (rnd.nextFloat() < 0.15f) 4f else 0.8f)
                }
                y += 0.55f
            }
        }
    }

    fun finish(s: Scenario, spawn: FloatArray, env: SceneEnv, drone: String = "avata",
               targets: List<DynamicObject> = emptyList(), thirdPersonDefault: Boolean = false): SceneData {
        val all = ArrayList<Aabb>(colliders)
        dyn.forEach { d -> d.collider?.let { all.add(it) } }
        return SceneData(s, m.toArray(), g.toArray(), all, gaps, dyn, spawn, env, floorY, drone, targets, thirdPersonDefault)
            .also { it.staticColliders = colliders.size }      // the moving boxes are appended after these
    }
}

/** Closed Catmull-Rom spline on the XZ plane, resampled to equal spacing. */
class RoadSpline(ctrl: List<FloatArray>, val samples: Int = 800) {
    val xs = FloatArray(samples); val zs = FloatArray(samples)
    val length: Float

    init {
        val dense = 6000
        val dx = FloatArray(dense + 1); val dz = FloatArray(dense + 1); val acc = FloatArray(dense + 1)
        val n = ctrl.size
        for (i in 0..dense) {
            val u = i.toFloat() / dense * n
            val seg = u.toInt() % n; val t = u - u.toInt()
            val p0 = ctrl[(seg - 1 + n) % n]; val p1 = ctrl[seg]; val p2 = ctrl[(seg + 1) % n]; val p3 = ctrl[(seg + 2) % n]
            dx[i] = cr(p0[0], p1[0], p2[0], p3[0], t); dz[i] = cr(p0[1], p1[1], p2[1], p3[1], t)
            if (i > 0) acc[i] = acc[i - 1] + sqrt((dx[i] - dx[i - 1]).let { it * it } + (dz[i] - dz[i - 1]).let { it * it })
        }
        length = acc[dense]
        var j = 0
        for (s in 0 until samples) {
            val target = length * s / samples
            while (j < dense - 1 && acc[j + 1] < target) j++
            val f = ((target - acc[j]) / max(acc[j + 1] - acc[j], 1e-4f)).coerceIn(0f, 1f)
            xs[s] = dx[j] + (dx[j + 1] - dx[j]) * f; zs[s] = dz[j] + (dz[j + 1] - dz[j]) * f
        }
    }

    private fun cr(a: Float, b: Float, c: Float, d: Float, t: Float): Float {
        val t2 = t * t; val t3 = t2 * t
        return 0.5f * (2 * b + (-a + c) * t + (2 * a - 5 * b + 4 * c - d) * t2 + (-a + 3 * b - 3 * c + d) * t3)
    }

    /** out = x, z, tangentX, tangentZ at distance d along the loop. */
    fun at(d: Float, out: FloatArray) {
        val step = length / samples
        var u = (d % length); if (u < 0) u += length
        val f = u / step; val i = f.toInt() % samples; val i2 = (i + 1) % samples; val fr = f - f.toInt()
        out[0] = xs[i] + (xs[i2] - xs[i]) * fr
        out[1] = zs[i] + (zs[i2] - zs[i]) * fr
        var tx = xs[i2] - xs[i]; var tz = zs[i2] - zs[i]
        val l = max(sqrt(tx * tx + tz * tz), 1e-5f); tx /= l; tz /= l
        out[2] = tx; out[3] = tz
    }
}

object Scenarios {
    @Volatile var carsFast = false
    // Car Chase race setup: which cars run (the train repeats them in this order), how many, and the time of day
    @Volatile var chaseCars: List<String> = listOf("sportscar", "every", "towner", "hijet")
    @Volatile var chaseCount = 4
    @Volatile var chaseTime = ChaseTime.GOLDEN
    @Volatile var qcTime = ChaseTime.DAY       // Quezon City: Day / Golden Hour / Night (lit windows and park lights)

    /** Quezon City's sky and light for the chosen time of day (the level itself doesn't change). */
    fun qcEnv(): SceneEnv = when (qcTime) { ChaseTime.DAY -> CITY_DAY; ChaseTime.GOLDEN -> GOLDEN; ChaseTime.NIGHT -> CITY_NIGHT }

    fun build(s: Scenario, tier: GapTier): SceneData = when (s) {
        Scenario.GAPS -> gapCourse(tier)
        Scenario.CAR_CHASE -> carChase()
        Scenario.WEDDING -> wedding()
        Scenario.REAL_ESTATE -> realEstate()
        Scenario.CONCERT -> concert()
        Scenario.SKATEPARK -> skatepark()
        Scenario.RESORT -> resort()
        Scenario.ARENA -> arena()
        Scenario.HOLO_GAPS -> holoGapRun()
        Scenario.HOLO_CHASE -> holoDriftChase()
        Scenario.QC_CIRCLE -> qcCircle()
        Scenario.DEATH_STAR -> deathStar()
    }

    // ------------------------------------------------------------------ Quezon City: Memorial Circle (real map)
    /** 1.4 x 0.9 km of Quezon City around the Memorial Circle, from OpenStreetMap (map data © OpenStreetMap contributors). */
    private fun qcCircle(): SceneData {
        val k = Kit(); val m = k.m
        m.ground(-1400f, -1400f, 1400f, 1400f, 0f, 0xD6DEC8)
        val city = CityModels.qcCircle
        if (city != null) {
            m.raw(city.mesh)
            k.colliders.addAll(city.colliders)
        }
        // Quezon Memorial Shrine, its plaza and the QC sign: Blender model (models/city/make_qc_shrine.py)
        // on the spot OpenStreetMap gives the shrine (its OSM outlines are left out of the city file)
        CityModels.qcShrine?.let { CityModels.placed(it, -253.7f, 83.83f) }?.let { m.raw(it.mesh); k.colliders.addAll(it.colliders) }
        // Quezon City Hall, just past the map's south edge at its real spot (own model, already in level coordinates)
        CityModels.qcCityHall?.let { m.raw(it.mesh); k.colliders.addAll(it.colliders) }
        // Inside the circle: lampposts, hedges, fairy lights, heart arches, food stalls, Liwasang Aurora flagpole and statue
        CityModels.qcPark?.let { m.raw(it.mesh); k.colliders.addAll(it.colliders) }
        // Traffic on Elliptical Road (one-way, counter-clockwise): three Suzuki Every minivans, the sports car, Towner and Hijet
        city?.let { CityModels.path(it, "Elliptical Road") }?.let { (pts, _) -> traffic(k, pts) }
        // Traffic on the avenues: each one-way side of the dual roads, from the city file (osm_city.py --carriageways)
        if (city != null) for ((name, cars) in AVENUE_CARS) CityModels.path(city, name)?.let { (pts, lanes) -> avenueTraffic(k, pts, lanes, cars) }
        // Start on the path south of the Quezon Memorial Shrine, facing north toward it (QC sign in front)
        return k.finish(Scenario.QC_CIRCLE, floatArrayOf(-251f, 3f, 135f, 0f), qcEnv(), drone = "avata").also { sd ->
            // trees come in two versions (osm_city.py --split-trees): full near the camera, simple far away
            CityModels.qcTrees?.let { sd.lodNear = it.mesh; sd.lodNearTris = CityModels.groupTris(it) }
            CityModels.qcTreesFar?.let { sd.lodFar = it.mesh; sd.lodFarTris = CityModels.groupTris(it) }
        }
    }

    /** Cars driving round a closed road from the city file, each in its own lane at a steady speed (same lane, same speed: no overtaking). */
    private fun traffic(k: Kit, pts: List<FloatArray>) {
        val road = RoadSpline(pts, 1000)
        val order = listOf("every", "sportscar", "every", "towner", "every", "hijet")
        val lane = floatArrayOf(-8.2f, -4.9f, -1.6f, 1.6f, 4.9f, 8.2f)     // across the 8-lane road
        val speed = floatArrayOf(11f, 10f, 9f, 9f, 8f, 7f)                 // m/s, faster on the inside (40-25 km/h)
        for ((i, name) in order.withIndex()) {
            val model = CarModels.cars[name] ?: continue
            val l = i % lane.size
            var dist = road.length * i / order.size
            var lastT = -1f
            val tmp = FloatArray(4)
            val half = max(1.2f, model.length * 0.37f)
            k.dynamicMesh(model.tris) { t, pose, col ->
                val dt = if (lastT < 0f) 0f else (t - lastT).coerceIn(0f, 0.1f)
                lastT = t
                dist += speed[l] * dt
                road.at(dist, tmp)
                pose.x = tmp[0] - tmp[3] * lane[l]; pose.z = tmp[1] + tmp[2] * lane[l]
                pose.yaw = Math.toDegrees(atan2(-tmp[2], -tmp[3]).toDouble()).toFloat()
                col!!.set(pose.x - half, 0f, pose.z - half, pose.x + half, model.height, pose.z + half)
            }
        }
    }

    /** Which cars drive each avenue side (mostly the light Suzuki Every to keep the level fast on phones). */
    private val AVENUE_CARS = listOf(
        "Commonwealth Avenue#1" to listOf("every", "hijet"), "Commonwealth Avenue#2" to listOf("every", "every"),
        "Quezon Avenue#2" to listOf("every", "sportscar"), "Quezon Avenue#4" to listOf("every"),      // the 4-lane main roads
        "North Avenue#1" to listOf("every"), "North Avenue#2" to listOf("every"),
    )

    /** Cars driving one way along an open road line; at the end of the line a car starts again at its beginning (hidden for the jump). */
    private fun avenueTraffic(k: Kit, pts: List<FloatArray>, lanes: Int, cars: List<String>) {
        val acc = FloatArray(pts.size)
        for (i in 1 until pts.size) acc[i] = acc[i - 1] + hypot(pts[i][0] - pts[i - 1][0], pts[i][1] - pts[i - 1][1])
        val length = acc.last()
        if (length < 50f) return
        fun at(d: Float, out: FloatArray) {
            val dd = d.coerceIn(0f, length)
            var i = 1
            while (i < pts.size - 1 && acc[i] < dd) i++
            val f = ((dd - acc[i - 1]) / max(acc[i] - acc[i - 1], 1e-3f)).coerceIn(0f, 1f)
            out[0] = pts[i - 1][0] + (pts[i][0] - pts[i - 1][0]) * f; out[1] = pts[i - 1][1] + (pts[i][1] - pts[i - 1][1]) * f
        }
        val n = lanes.coerceIn(2, 5)
        for ((ci, name) in cars.withIndex()) {
            val model = CarModels.cars[name] ?: continue
            val lane = ((ci % n) - (n - 1) / 2f) * 3.2f
            val speed = 13f - 2f * ci                                   // 47 km/h, 40 km/h
            var dist = length * (0.15f + 0.5f * ci)
            var lastT = -1f
            val a = FloatArray(2); val b = FloatArray(2)
            val half = max(1.2f, model.length * 0.37f)
            k.dynamicMesh(model.tris) { t, pose, col ->
                val dt = if (lastT < 0f) 0f else (t - lastT).coerceIn(0f, 0.1f)
                lastT = t
                dist += speed * dt
                if (dist > length) dist -= length
                at(dist - 3f, a); at(dist + 3f, b)
                val tx = b[0] - a[0]; val tz = b[1] - a[1]; val tl = max(hypot(tx, tz), 1e-3f)
                val ux = tx / tl; val uz = tz / tl
                pose.x = (a[0] + b[0]) / 2 - uz * lane; pose.z = (a[1] + b[1]) / 2 + ux * lane
                pose.yaw = Math.toDegrees(atan2(-ux, -uz).toDouble()).toFloat()
                pose.visible = dist > 4f && dist < length - 4f
                if (pose.visible) col!!.set(pose.x - half, 0f, pose.z - half, pose.x + half, model.height, pose.z + half)
                else col!!.set(0f, -99f, 0f, 0f, -98f, 0f)
            }
        }
    }

    // ------------------------------------------------------------------ Death Star (practice, in space)
    // The station is Mark's STL at 1 km across (models/deathstar/make_deathstar.py), centred on (0, 0, 0),
    // dish to the west. A reactor tunnel (our own design, built here) runs in from the east along +X at the
    // equator, crossing the trench, to a reactor hall in the middle. Ships from his STL files at real size fly loops.
    private const val DS_TW = 15f       // tunnel half width (z)
    private const val DS_TH = 12f       // tunnel half height (y)
    private const val DS_HALL = 80f     // reactor hall half size (inside)
    private const val DS_MOUTH = 456f   // top of the tunnel: the trench floor (r 455), where the mouth opens

    private fun deathStar(): SceneData {
        val k = Kit(); val m = k.m
        k.floorY = -3000f
        CityModels.deathStar?.let { m.raw(it.mesh) }
        spaceSky(k)
        reactorTunnel(k)
        // Practice gates round the station, ~60 m above the trench, plus one over the north pole
        squareGate(k, 0f, 0f, -560f, 0, 30f, "Orbit North")
        squareGate(k, -560f, 0f, 0f, 2, 30f, "Orbit West")
        squareGate(k, 0f, 0f, 560f, 0, 30f, "Orbit South")
        squareGate(k, 0f, 560f, 0f, 0, 30f, "North Pole")
        val ships = shipLoops(k)
        // Start 60 m above the trench, 145 m before the tunnel, flying along the trench toward it (station "down": the floor is below).
        val a0 = -0.26f
        val sc = k.finish(Scenario.DEATH_STAR, floatArrayOf(560f * cos(a0), 0f, 560f * sin(a0), atan2(-sin(a0), -cos(a0))), SPACE,
            drone = "avata", targets = ships)
        sc.ceiling = 3000f; sc.far = 3200f
        // Orbital physics: gravity set so a circular orbit 610 m from the centre is 22 m/s, the ships' speed
        // (their loops are real orbits); 1.2 m/s^2 at the surface. Blends in from 560 to 600 m from the centre.
        sc.orbitGM = 22f * 22f * 610f
        CityModels.deathStarR?.let {
            sc.shell = StationShell(0f, 0f, 0f, it, Aabb(DS_HALL, -DS_TH, -DS_TW, 470f, DS_TH, DS_TW), band = CityModels.deathStarBand)
        }
        // "Down" is the station: up points away from its centre; in the tunnel and the hall, up is along the tunnel (+X)
        sc.upAt = { x, y, z, out ->
            if ((abs(x) <= DS_HALL + 4f && abs(y) <= DS_HALL + 4f && abs(z) <= DS_HALL + 4f) ||
                (x in DS_HALL..470f && abs(y) < DS_TH + 2f && abs(z) < DS_TW + 2f)) { out[0] = 1f; out[1] = 0f; out[2] = 0f }
            else { val l = sqrt(x * x + y * y + z * z).coerceAtLeast(1f); out[0] = x / l; out[1] = y / l; out[2] = z / l }
        }
        // Autopilot route: over the mouth in the trench, down the shaft, through the three baffle windows, round the core,
        // through the Reactor core gate, stop just past it
        sc.engage = EngageSpot(470f, 0f, 0f, 80f, 460f, floatArrayOf(535f, 0f, 0f), listOf(
            floatArrayOf(480f, -1f, 0f), floatArrayOf(452f, -2f, -2f), floatArrayOf(425f, -4f, -7f), floatArrayOf(400f, -4f, -8f),
            floatArrayOf(350f, 0f, 0f), floatArrayOf(300f, 4f, 7f), floatArrayOf(250f, 0f, 3f), floatArrayOf(200f, -5f, 0f),
            floatArrayOf(140f, -1f, 0f), floatArrayOf(84f, 0f, 0f), floatArrayOf(50f, 0f, 30f), floatArrayOf(10f, 0f, 42f),
            floatArrayOf(-28f, 0f, 22f), floatArrayOf(-42f, 0f, 4f), floatArrayOf(-50f, 0f, 0f), floatArrayOf(-64f, 0f, 0f),
        ), 465f, 16f, 9f) { px, py, pz -> !(sqrt(px * px + py * py + pz * pz) < 497f && abs(py) < 18f) }   // in the trench: already lined up
        return sc
    }

    /** Stars on a far sphere and a bright sun disc (emissive, seeded so they never move). */
    private fun spaceSky(k: Kit) {
        val rnd = java.util.Random(1977)
        val r = 2200f
        fun spot(ux: Float, uy: Float, uz: Float, size: Float, color: Int, b: LowPolyMeshBuilder) {
            // two tangent directions
            val ax = if (abs(uy) < 0.9f) 0f else 1f; val ay = if (abs(uy) < 0.9f) 1f else 0f
            var tx = ay * uz; var ty = -ax * uz; var tz = ax * uy - ay * ux          // a x u
            val tl = sqrt(tx * tx + ty * ty + tz * tz); tx /= tl; ty /= tl; tz /= tl
            val bx = uy * tz - uz * ty; val by = uz * tx - ux * tz; val bz = ux * ty - uy * tx
            val cx = ux * r; val cy = uy * r; val cz = uz * r; val h = size / 2
            b.quad(cx - tx * h - bx * h, cy - ty * h - by * h, cz - tz * h - bz * h,
                cx + tx * h - bx * h, cy + ty * h - by * h, cz + tz * h - bz * h,
                cx + tx * h + bx * h, cy + ty * h + by * h, cz + tz * h + bz * h,
                cx - tx * h + bx * h, cy - ty * h + by * h, cz - tz * h + bz * h, color, 1f)
        }
        repeat(1400) {
            val y = rnd.nextFloat() * 2f - 1f; val a = rnd.nextFloat() * 2f * PIf; val h = sqrt(1f - y * y)
            val bright = rnd.nextFloat()
            val c = if (bright > 0.93f) 0xFFFFFF else if (bright > 0.7f) 0xC8D2E6 else 0x7E8698
            spot(h * cos(a), y, h * sin(a), 2.2f + bright * 3.5f, c, k.m)
        }
        val sd = SPACE.sunDir; val sl = sqrt(sd[0] * sd[0] + sd[1] * sd[1] + sd[2] * sd[2])
        spot(sd[0] / sl, sd[1] / sl, sd[2] / sl, 90f, 0xFFF6E8, k.m)
        spot(sd[0] / sl, sd[1] / sl, sd[2] / sl, 260f, 0xFFE2B0, k.g)
    }

    /** Square fly-through frame across [axis] (0 = fly along X, 2 = along Z), opening [size] m, glowing edge. */
    private fun squareGate(k: Kit, cx: Float, cy: Float, cz: Float, axis: Int, size: Float, label: String, color: Int = 0x2DE2FF) {
        val h = size / 2; val bar = 2.5f; val d = 1.5f
        if (axis == 0) {
            k.solidMM(cx - d, cy + h, cz - h - bar, cx + d, cy + h + bar, cz + h + bar, color, 1f)
            k.solidMM(cx - d, cy - h - bar, cz - h - bar, cx + d, cy - h, cz + h + bar, color, 1f)
            k.solidMM(cx - d, cy - h, cz - h - bar, cx + d, cy + h, cz - h, color, 1f)
            k.solidMM(cx - d, cy - h, cz + h, cx + d, cy + h, cz + h + bar, color, 1f)
            k.gap(cx - d - 1f, cy - h, cz - h, cx + d + 1f, cy + h, cz + h, label, 0)
        } else {
            k.solidMM(cx - h - bar, cy + h, cz - d, cx + h + bar, cy + h + bar, cz + d, color, 1f)
            k.solidMM(cx - h - bar, cy - h - bar, cz - d, cx + h + bar, cy - h, cz + d, color, 1f)
            k.solidMM(cx - h - bar, cy - h, cz - d, cx - h, cy + h, cz + d, color, 1f)
            k.solidMM(cx + h, cy - h, cz - d, cx + h + bar, cy + h, cz + d, color, 1f)
            k.gap(cx - h, cy - h, cz - d - 1f, cx + h, cy + h, cz + d + 1f, label, 2)
        }
    }

    /** Reactor tunnel from the east face to the hall, three baffle walls, and the reactor hall with its core. */
    private fun reactorTunnel(k: Kit) {
        val m = k.m
        val wall = 0x4E545C; val floor = 0x3A3F46; val roof = 0x444950; val lite = 0x9FE8FF
        val x0 = DS_HALL + 4f; val x1 = DS_MOUTH
        // The mouth: a hole in the trench floor (r 455) with a glowing frame round it, then the tunnel shell down to the hall
        val c0 = DS_MOUTH
        for (s in floatArrayOf(-1f, 1f)) {
            m.boxMinMax(455f, s * (DS_TH + 0.3f) - 0.5f, -DS_TW - 1f, 455.12f, s * (DS_TH + 0.3f) + 0.5f, DS_TW + 1f, lite, 1f)
            m.boxMinMax(455f, -DS_TH - 1f, s * (DS_TW + 0.3f) - 0.5f, 455.12f, DS_TH + 1f, s * (DS_TW + 0.3f) + 0.5f, lite, 1f)
        }
        k.solidMM(x0, -DS_TH - 3f, -DS_TW - 3f, c0, -DS_TH, DS_TW + 3f, floor)
        k.solidMM(x0, DS_TH, -DS_TW - 3f, c0, DS_TH + 3f, DS_TW + 3f, roof)
        k.solidMM(x0, -DS_TH, -DS_TW - 3f, c0, DS_TH, -DS_TW, wall)
        k.solidMM(x0, -DS_TH, DS_TW, c0, DS_TH, DS_TW + 3f, wall)
        k.gap(447f, -DS_TH, -DS_TW, 455f, DS_TH, DS_TW, "Tunnel entrance", 0)   // just inside the mouth, under the trench floor
        // Light ribs every 25 m and a dashed amber centre line
        var x = x0 + 10f
        while (x < x1 - 4f) {
            m.boxMinMax(x, -DS_TH, -DS_TW, x + 0.6f, DS_TH, -DS_TW + 0.08f, lite, 1f)
            m.boxMinMax(x, -DS_TH, DS_TW - 0.08f, x + 0.6f, DS_TH, DS_TW, lite, 1f)
            m.boxMinMax(x, DS_TH - 0.08f, -DS_TW, x + 0.6f, DS_TH, DS_TW, lite, 1f)
            x += 25f
        }
        x = x0 + 4f
        while (x < x1 - 4f) { m.boxMinMax(x, -DS_TH, -0.4f, x + 4f, -DS_TH + 0.06f, 0.4f, 0xFFB347, 1f); x += 10f }
        // Baffles: a wall across the tunnel with one 8 m window, in a different corner each time
        val baffles = listOf(floatArrayOf(400f, -8f, -4f), floatArrayOf(300f, 7f, 4f), floatArrayOf(200f, 0f, -5f))
        for ((i, b) in baffles.withIndex()) {
            val bx = b[0]; val oz = b[1]; val oy = b[2]
            k.wallZ(bx, -DS_TW, DS_TW, -DS_TH, DS_TH, listOf(floatArrayOf(oz - 4f, oz + 4f, oy - 4f, oy + 4f)), 0x5F666F, t = 1.6f)
            k.bars(m, 1.7f, 8f, 8f, bx, oy, oz, 0.18f, 0xFF5A4E)
            k.bars(k.g, 1.7f, 8f, 8f, bx, oy, oz, 0.6f, 0xFF5A4E)
            k.gap(bx - 1.6f, oy - 4f, oz - 4f, bx + 1.6f, oy + 4f, oz + 4f, "Baffle ${i + 1}", 0)
        }
        // Reactor hall: hollow cube, tunnel comes in through the east wall
        val H = DS_HALL; val T = 4f; val hall = 0x353A41
        k.wallZ(H + T / 2, -H - T, H + T, -H - T, H + T, listOf(floatArrayOf(-DS_TW, DS_TW, -DS_TH, DS_TH)), hall, t = T)
        k.solidMM(-H - T, -H - T, -H - T, -H, H + T, H + T, hall)
        k.solidMM(-H - T, -H - T, -H - T, H + T, -H, H + T, 0x2E3238)
        k.solidMM(-H - T, H, -H - T, H + T, H + T, H + T, hall)
        k.solidMM(-H - T, -H - T, -H - T, H + T, H + T, -H, hall)
        k.solidMM(-H - T, -H - T, H, H + T, H + T, H + T, hall)
        // Wall light bands
        for (yy in floatArrayOf(-40f, 0f, 40f)) {
            m.boxMinMax(-H + 0.02f, yy, -H, -H + 0.1f, yy + 1f, H, lite, 1f)
            m.boxMinMax(-H, yy, -H + 0.02f, H, yy + 1f, -H + 0.1f, lite, 1f)
            m.boxMinMax(-H, yy, H - 0.1f, H, yy + 1f, H - 0.02f, lite, 1f)
        }
        // The core: a glowing ball on a shaft from floor to ceiling, with a ring round it
        val coreR = 18f
        m.sphere(0f, 0f, 0f, coreR, 0xFFD27A, 1f, seg = 16, rings = 10)
        k.g.sphere(0f, 0f, 0f, coreR * 1.5f, 0xFF9A3C, 1f, seg = 16, rings = 10)
        k.col(-coreR * 0.8f, -coreR * 0.8f, -coreR * 0.8f, coreR * 0.8f, coreR * 0.8f, coreR * 0.8f)
        k.col(-coreR * 0.5f, -coreR, -coreR * 0.5f, coreR * 0.5f, coreR, coreR * 0.5f)
        k.col(-coreR, -coreR * 0.5f, -coreR * 0.5f, coreR, coreR * 0.5f, coreR * 0.5f)
        k.col(-coreR * 0.5f, -coreR * 0.5f, -coreR, coreR * 0.5f, coreR * 0.5f, coreR)
        k.solid(0f, -H, 0f, 7f, H - coreR + 2f, 7f, 0x50565E)
        k.solid(0f, coreR - 2f, 0f, 7f, H - coreR + 2f, 7f, 0x50565E)
        m.flatRing(coreR + 8f, coreR + 10f, 0x2DE2FF, y = 0f, segs = 48, emit = 1f)
        // Four energy pylons in the corners
        for (sx in floatArrayOf(-1f, 1f)) for (sz in floatArrayOf(-1f, 1f)) {
            k.solid(sx * 55f, -H, sz * 55f, 5f, 2 * H, 5f, 0x454B53)
            for (yy in floatArrayOf(-50f, -20f, 10f, 40f)) m.box(sx * 55f, yy, sz * 55f, 5.6f, 1.2f, 5.6f, 0xFF9A3C, 1f)
        }
        // Core gate on the far (west) side: fly round the core and through it, then back out
        squareGate(k, -50f, 0f, 0f, 0, 20f, "Reactor core", color = 0xFF5A4E)
    }

    /**
     * Ships on loops round the station at real size, the station below them: in the trench the X-wing with two
     * TIE fighters behind; outside the Falcon with a TIE on its tail; all anticlockwise from above at 22 m/s (80 km/h).
     * The DeLorean flies its own lower loop the other way at 17 m/s (61 km/h). Returns the ships as chase targets.
     */
    private fun shipLoops(k: Kit): List<DynamicObject> {
        val ships = CityModels.ships
        class Slot(val name: String, val behind: Float, val out: Float, val up: Float, val weave: Float)
        // Trench run: the X-wing chased by two TIE fighters along the middle of the trench (floor 455, rims ~497)
        val trench = listOf(Slot("xwing", 0f, 0f, 0f, 2f), Slot("tie", 30f, 0f, -7f, 3f), Slot("tie", 45f, 0f, 7f, 3f))
        // Outside: the Falcon with a TIE on its tail
        val outside = listOf(Slot("falcon", 0f, 0f, 0f, 0f), Slot("tie", 70f, 0f, 8f, 9f))
        fun loop(s: Slot, cy: Float, r: Float, v: Float, dir: Float, start: Float) {
            val c = ships[s.name] ?: return
            var lo = floatArrayOf(1e9f, 1e9f, 1e9f); var hi = floatArrayOf(-1e9f, -1e9f, -1e9f)
            for (i in c.mesh.indices step 10) for (a in 0..2) { lo[a] = min(lo[a], c.mesh[i + a]); hi[a] = max(hi[a], c.mesh[i + a]) }
            // ships fly with the station below them (rolled 90°), so the box is as tall as the ship is wide
            val half = 0.5f * max(hi[0] - lo[0], hi[2] - lo[2]); val halfY = 0.5f * max(hi[0] - lo[0], hi[1] - lo[1]) + 0.5f
            val rr = r + s.out
            var th = start - dir * s.behind / rr
            var lastT = -1f
            k.dynamicMesh(c.mesh) { t, pose, col ->
                val dt = if (lastT < 0f) 0f else (t - lastT).coerceIn(0f, 0.1f)
                lastT = t
                th += dir * v / rr * dt
                val wv = s.weave * sin(t * 0.9f + s.behind)
                pose.x = rr * cos(th); pose.z = rr * sin(th)
                pose.y = cy + s.up + wv
                val fx = -sin(th) * dir; val fz = cos(th) * dir
                pose.yaw = Math.toDegrees(atan2(-fx, -fz).toDouble()).toFloat()
                // the station is "down": roll so the ship's top points straight away from the centre, wherever it is
                val up = Math.toDegrees(kotlin.math.acos((pose.y / sqrt(pose.x * pose.x + pose.y * pose.y + pose.z * pose.z)).toDouble())).toFloat()
                pose.roll = dir * (up - 0.6f * s.weave * cos(t * 0.9f + s.behind))
                col!!.set(pose.x - half, pose.y - halfY, pose.z - half, pose.x + half, pose.y + halfY, pose.z + half)
            }
        }
        val first = k.dyn.size
        for (s in trench) loop(s, 0f, 476f, 22f, 1f, -0.05f)
        for (s in outside) loop(s, 70f, 610f, 22f, 1f, 0.6f)
        loop(Slot("delorean", 0f, 0f, 0f, 4f), -170f, 560f, 17f, -1f, 2.4f)
        return k.dyn.subList(first, k.dyn.size).toList()
    }

    // ------------------------------------------------------------------ Gap practice course
    private fun gapCourse(tier: GapTier): SceneData {
        val k = Kit(); val m = k.m; val c = tier.clearance
        m.ground(-200f, -260f, 200f, 80f, 0f, 0x6FA055)
        m.ground(-6f, -132f, 6f, 12f, 0.01f, 0x8C8C86)
        k.scenery(260f, 11, 14)

        // Start banner (fly under it)
        k.solid(-5f, 0f, 2f, 0.3f, 4.2f, 0.3f, 0xEEEEEE); k.solid(5f, 0f, 2f, 0.3f, 4.2f, 0.3f, 0xEEEEEE)
        k.solidMM(-5f, 3.6f, 1.95f, 5f, 4.2f, 2.05f, 0x2DE2FF, emit = 1f)
        k.gap(-4.8f, 0f, 1.6f, 4.8f, 3.6f, 2.4f, "Start", 2)

        // 1. Vertical wall slits
        val slitX = floatArrayOf(0f, 1.6f, -1.6f)
        for (i in slitX.indices) {
            val wz = -12f - i * 8f; val sx = slitX[i]
            k.wallX(wz, -5f, 5f, 0f, 5f, listOf(floatArrayOf(sx - c / 2, sx + c / 2, 0.4f, 3.0f)),
                if (i % 2 == 0) 0xC9B79C else 0xB5A48A, t = 0.35f)
            m.box(sx, 3.0f, wz, c + 0.3f, 0.12f, 0.4f, 0x2DE2FF, emit = 1f)
            k.gap(sx - c / 2, 0.4f, wz - 0.45f, sx + c / 2, 3.0f, wz + 0.45f, "Wall slit ${i + 1}", 2)
        }

        // 2. Under-table and bar gaps
        val tY = max(c, 0.5f); val tz = -38f
        k.solid(0f, tY, tz, 2.6f, 0.08f, 1.4f, 0x8B5A2B)
        for (sx in floatArrayOf(-1.2f, 1.2f)) for (sz in floatArrayOf(-0.6f, 0.6f)) k.solid(sx, 0f, tz + sz, 0.08f, tY, 0.08f, 0x5C3A1A)
        k.gap(-1.15f, 0f, tz - 0.75f, 1.15f, tY, tz + 0.75f, "Under table", 2)
        val bz = -46f; val low = 0.7f
        k.solidMM(-3f, 0.4f, bz - 0.1f, 3f, low, bz + 0.1f, 0xD04040)
        k.solidMM(-3f, low + c, bz - 0.1f, 3f, low + c + 0.3f, bz + 0.1f, 0xD04040)
        k.solid(-3.1f, 0f, bz, 0.2f, 3f, 0.2f, 0x444444); k.solid(3.1f, 0f, bz, 0.2f, 3f, 0.2f, 0x444444)
        k.gap(-3f, low, bz - 0.45f, 3f, low + c, bz + 0.45f, "Bar gap", 2)

        // 3. Warehouse shelf tunnel
        val w = c + 0.5f; val roof = c + 1.0f; val z0 = -54f; val z1 = -66f
        for (side in floatArrayOf(-1f, 1f)) {
            val xIn = side * w / 2; val xOut = side * (w / 2 + 1.2f)
            k.col(xIn, 0f, z1, xOut, 3.6f, z0)
            var z = z0
            while (z >= z1) { m.box((xIn + xOut) / 2, 0f, z, 1.2f, 3.6f, 0.1f, 0xE07B20); z -= 2f } // uprights
            for (lvl in 0..3) {
                val y = lvl * 1.15f
                m.boxMinMax(min(xIn, xOut), y, z1, max(xIn, xOut), y + 0.08f, z0, 0x2F5D8A)
                var zz = z0 - 0.6f
                while (zz > z1 + 0.4f) {
                    if (lvl < 3) m.box((xIn + xOut) / 2, y + 0.08f, zz, 1.0f, 0.7f, 0.9f, if ((zz * 3).toInt() % 2 == 0) 0xC8A06A else 0xB08850)
                    zz -= 1.3f
                }
            }
        }
        k.solidMM(-w / 2 - 1.2f, roof, z1, w / 2 + 1.2f, roof + 0.2f, z0, 0xE0A030)
        k.gap(-w / 2, 0f, z1, w / 2, roof, z0, "Shelf tunnel", 2)

        // 4. S-curve tree canyon
        val hw = c * 1.1f + 0.35f
        fun cxAt(z: Float) = 3.5f * sin((-74f - z) / 30f * 2f * PIf)
        var z = -74f
        while (z > -104f) {
            val cx = cxAt(z)
            k.tree(cx - hw - 0.35f, z, 6.5f, 0x2F7A3A); k.tree(cx + hw + 0.35f, z, 6.5f, 0x3E8E41)
            z -= 1.4f
        }
        for (gz in floatArrayOf(-80f, -89f, -98f)) {
            val cx = cxAt(gz)
            k.gap(cx - hw, 0f, gz - 0.3f, cx + hw, 1.9f, gz + 0.3f, "Tree canyon", 2)
        }

        // 5. Moving sliding gates
        for (i in 0..1) {
            val gz = -112f - i * 8f; val half = 2.2f; val phase = i * 1.7f
            k.solid(-half - 0.15f, 0f, gz, 0.3f, 3f, 0.3f, 0x555555)
            k.solid(half + 0.15f, 0f, gz, 0.3f, 3f, 0.3f, 0x555555)
            k.solid(0f, 2.6f, gz, 2 * half + 0.6f, 0.4f, 0.3f, 0x555555)
            val zone = k.gap(-c / 2, 0f, gz - 0.35f, c / 2, 2.6f, gz + 0.35f, "Sliding gate ${i + 1}", 2)
            fun gapCenter(t: Float) = (half - c / 2 - 0.1f) * sin(t * 0.7f + phase)
            k.dynamic(collider = true, build = { box(0f, 0f, 0f, 1f, 2.6f, 0.12f, 0xE6B422) }) { t, p, col ->
                val gx = gapCenter(t); val left = -half; val right = gx - c / 2
                p.x = (left + right) / 2; p.z = gz; p.sx = max(right - left, 0.01f)
                col!!.set(left, 0f, gz - 0.06f, right, 2.6f, gz + 0.06f)
                zone.box.minX = gx - c / 2; zone.box.maxX = gx + c / 2
            }
            k.dynamic(collider = true, build = { box(0f, 0f, 0f, 1f, 2.6f, 0.12f, 0xE6B422) }) { t, p, col ->
                val gx = gapCenter(t); val left = gx + c / 2; val right = half
                p.x = (left + right) / 2; p.z = gz; p.sx = max(right - left, 0.01f)
                col!!.set(left, 0f, gz - 0.06f, right, 2.6f, gz + 0.06f)
            }
        }
        // Finish arch
        k.arch(0f, -128f, 0f, 3f, 0.4f, 0.5f, 0x2DE2FF, emit = 1f)
        k.gap(-2.6f, 0f, -128.4f, 2.6f, 2.8f, -127.6f, "Finish", 2)
        for (i in 0 until 12) k.tree(-12f + (i % 2) * 24f, -10f - i * 10f, 7f)
        return k.finish(Scenario.GAPS, floatArrayOf(0f, 1.4f, 7f, 0f), DAY)
    }

    // ------------------------------------------------------------------ Car chase: drift circuit
    private fun carChase(): SceneData {
        val k = Kit(); val m = k.m
        // A tight closed circuit (~440 m): main straight with grandstand, sweeper, hairpins and an S-bend, 12 m wide.
        val ctrl = listOf(
            -60f to 20f, 0f to 20f, 50f to 20f, 78f to 5f, 80f to -25f, 62f to -48f, 40f to -44f,
            22f to -30f, 2f to -34f, -25f to -55f, -55f to -60f, -80f to -35f, -82f to 0f,
        ).map { floatArrayOf(it.first, it.second) }
        val road = RoadSpline(ctrl, 900)
        val n = road.samples; val step = road.length / n
        val rw = 12f
        m.ground(-420f, -420f, 420f, 420f, 0f, 0x6E9A4E)
        m.ground(-108f, -84f, 108f, 50f, 0.015f, 0x9A9C96)            // paved run-off around the track
        k.scenery(330f, 21, 16)
        val p = FloatArray(4); val q = FloatArray(4)
        // signed curvature (+ = turning left), from the tangent change over 12 m
        fun curv(s: Float): Float {
            road.at(s - 6f, p); val ax = p[2]; val az = p[3]
            road.at(s + 6f, p); val bx = p[2]; val bz = p[3]
            return -(ax * bz - az * bx) / 12f
        }
        fun strip(o0: Float, o1: Float, y: Float, color: Int, emit: Float = 0f) {
            val nx = -p[3]; val nz = p[2]; val nx2 = -q[3]; val nz2 = q[2]
            m.quad(p[0] + nx * o0, y, p[1] + nz * o0, p[0] + nx * o1, y, p[1] + nz * o1,
                q[0] + nx2 * o1, y, q[1] + nz2 * o1, q[0] + nx2 * o0, y, q[1] + nz2 * o0, color, emit)
        }
        for (i in 0 until n) {
            road.at(i * step, p); road.at((i + 1) * step, q)
            strip(-rw / 2, rw / 2, 0.03f, if (i % 2 == 0) 0x3A3D42 else 0x36393E)
            val c = curv(i * step)
            val corner = abs(c) > 0.025f
            for (side in floatArrayOf(-1f, 1f)) {
                if (corner) strip(side * rw / 2, side * (rw / 2 + 1f), 0.045f, if ((i / 2) % 2 == 0) 0xD8262B else 0xF2F2F2)   // kerbs
                else strip(side * (rw / 2 - 0.35f), side * (rw / 2 - 0.2f), 0.04f, 0xF2F2F2)                                  // edge line
            }
            // tyre walls on the outside of the bends, guard rails elsewhere
            val nx = -p[3]; val nz = p[2]
            if (corner && i % 3 == 0) {
                val out = -Math.signum(c) * (rw / 2 + 4.5f)
                val tx = p[0] + nx * out; val tz = p[1] + nz * out
                m.prism(tx, 0f, tz, 0.45f, 0.95f, 8, 0x1E1E20)
                m.prism(tx, 0.95f, tz, 0.45f, 0.08f, 8, if ((i / 3) % 2 == 0) 0xE8E8E8 else 0xD8262B)
                k.col(tx - 0.45f, 0f, tz - 0.45f, tx + 0.45f, 1.03f, tz + 0.45f)
            } else if (!corner) for (side in floatArrayOf(-1f, 1f)) {
                val o = side * (rw / 2 + 3.5f); val nx2 = -q[3]; val nz2 = q[2]
                val ax = p[0] + nx * o; val az = p[1] + nz * o; val bx = q[0] + nx2 * o; val bz = q[1] + nz2 * o
                m.quad(ax, 0.5f, az, bx, 0.5f, bz, bx, 0.78f, bz, ax, 0.78f, az, 0xB8BEC4)
                if (i % 6 == 0) k.solid(ax, 0f, az, 0.15f, 0.8f, 0.15f, 0x7A7F85)
            }
        }

        // Gantries over the track: fly under them cleanly (start/finish, back straight, S-bend exit)
        for ((gi, f) in floatArrayOf(0.13f, 0.62f, 0.45f).withIndex()) {
            road.at(road.length * f, p)
            val nx = -p[3]; val nz = p[2]
            for (side in floatArrayOf(-1f, 1f)) k.solid(p[0] + nx * side * 7.2f, 0f, p[1] + nz * side * 7.2f, 0.7f, 5.8f, 0.7f, 0x5A5F66)
            val yawDeg = Math.toDegrees(atan2(-nz, nx).toDouble()).toFloat()
            m.at(p[0], 4.8f, p[1], yawDeg) {
                m.box(0f, 0f, 0f, 15f, 1f, 0.8f, if (gi == 0) 0xF2F2F2 else 0xD8262B)
                if (gi == 0) for (j in 0 until 15) m.box(-7f + j, 0.25f, -0.42f, 0.5f, 0.5f, 0.02f, 0x111111)   // chequered band
            }
            val ex = abs(nx) * 7.5f + abs(nz) * 0.4f; val ez = abs(nz) * 7.5f + abs(nx) * 0.4f
            k.col(p[0] - ex, 4.8f, p[1] - ez, p[0] + ex, 5.8f, p[1] + ez)
            val axis = if (abs(p[2]) > abs(p[3])) 0 else 2
            val gx = if (axis == 0) 0.9f else 6.8f; val gz = if (axis == 0) 6.8f else 0.9f
            k.gap(p[0] - gx, 0f, p[1] - gz, p[0] + gx, 4.8f, p[1] + gz, if (gi == 0) "Start / Finish" else "Gantry ${gi + 1}", axis)
        }

        // Grandstand along the main straight (outside, facing the track), with a crowd
        val shirts = intArrayOf(0xE63946, 0x2A9D8F, 0xF4A261, 0x457B9D, 0xFFFFFF, 0xE9C46A)
        for (row in 0 until 5) {
            val zz = 33f + row * 1.6f; val yy = row * 0.8f
            k.solidMM(-45f, 0f, zz - 0.8f, 45f, yy + 0.45f, zz + 0.8f, 0xB0B4B8)
            var x = -44f
            while (x < 44f) {
                if (((x * 3).toInt() + row * 5) % 4 != 0) m.person(x, zz - 0.1f, 0f, shirts[((x * 7).toInt() + row).mod(shirts.size)], y = yy, seated = true)
                x += 1.1f
            }
        }
        k.solidMM(-46f, 0f, 41.5f, 46f, 8f, 42.5f, 0x8A8F96)          // back wall
        m.boxMinMax(-47f, 8f, 31f, 47f, 8.3f, 43f, 0xD8262B)           // roof
        for (x in floatArrayOf(-46f, 0f, 46f)) k.solid(x, 0f, 31.5f, 0.4f, 8f, 0.4f, 0x8A8F96)
        // light towers around the circuit
        for ((lx, lz) in listOf(-95f to -40f, 95f to -40f, 0f to -75f, -95f to 30f, 95f to 30f)) {
            k.pillar(lx, lz, 0.35f, 16f, 0x9AA0A6)
            m.box(lx, 16f, lz, 3f, 1.2f, 0.6f, 0xFFF6D0, emit = 1f)
        }
        // At night: amber marker lights along the track edges so the circuit shows in the dark
        if (chaseTime == ChaseTime.NIGHT) for (i in 0 until n step 18) {
            road.at(i * step, p)
            for (side in floatArrayOf(-1f, 1f)) {
                val o = side * (rw / 2 + 1.6f)
                m.box(p[0] - p[3] * o, 0.05f, p[1] + p[2] * o, 0.25f, 0.18f, 0.25f, 0xFFB347, emit = 1f)
            }
        }

        // The chosen cars drift in a train 9 m apart (slip angle grows with the bend, the lead car sets the pace).
        // Default: the sports car leads, then the Suzuki Every, the Asia Towner and the Daihatsu Hijet.
        val picked = chaseCars.ifEmpty { listOf("sportscar", "every", "towner", "hijet") }
        val count = chaseCount.coerceIn(1, 8)
        val order = List(count) { picked[it % picked.size] }
        val paint = mapOf("sportscar" to 0xE8322E, "every" to 0xE6DCC2, "towner" to 0x2E7BE8, "hijet" to 0xECECE6)
        var s0 = 30f + 9f * (count - 1); var lastT = -1f
        val beta = FloatArray(order.size)
        val tmp = FloatArray(4)
        for ((nCar, name) in order.withIndex()) {
            val model = CarModels.cars[name]
            val half = model?.let { max(1.2f, it.length * 0.37f) } ?: 1.6f
            val tall = model?.height ?: 1.25f
            val move: (Float, Pose, Aabb?) -> Unit = { t, pose, col ->
                if (nCar == 0) {   // the lead car advances the shared pace once per frame: slower into tight bends
                    val dt = if (lastT < 0f) 0f else (t - lastT).coerceIn(0f, 0.1f)
                    lastT = t
                    val vmax = if (carsFast) 24f else 15f; val vmin = if (carsFast) 12f else 8f
                    s0 += (vmax - (vmax - vmin) * min(1f, abs(curv(s0 + 8f)) / 0.07f)) * dt
                }
                val s = s0 - nCar * 9f
                road.at(s, tmp)
                val want = (curv(s) * 12f).coerceIn(-0.8f, 0.8f)
                beta[nCar] += (want - beta[nCar]) * 0.06f
                val wide = -beta[nCar] * 1.8f + 0.5f * nCar * Math.signum(beta[nCar])
                pose.x = tmp[0] - tmp[3] * wide; pose.z = tmp[1] + tmp[2] * wide
                pose.yaw = Math.toDegrees((atan2(-tmp[2], -tmp[3]) + beta[nCar]).toDouble()).toFloat()
                col!!.set(pose.x - half, 0f, pose.z - half, pose.x + half, tall, pose.z + half)
            }
            if (model != null) k.dynamicMesh(model.tris, animate = move)
            else k.dynamic(collider = true, build = { car(paint[name] ?: 0xE8322E) }, animate = move)
        }
        road.at(road.length - 14f, p)           // start behind the last car
        val env = when (chaseTime) { ChaseTime.DAY -> DAY; ChaseTime.GOLDEN -> GOLDEN; ChaseTime.NIGHT -> NIGHT }
        return k.finish(Scenario.CAR_CHASE, floatArrayOf(p[0], 3f, p[1], atan2(p[2], -p[3])), env, drone = "avata", targets = k.dyn.toList())
    }

    // ------------------------------------------------------------------ Outdoor wedding (cliffside garden)
    private fun wedding(): SceneData {
        val k = Kit(); val m = k.m
        k.floorY = -25f
        m.ground(-90f, -70f, 90f, 70f, 0f, 0x7DBB5A)
        k.col(-90f, -25f, -70f, 90f, 0f, 70f)                       // the cliff-top lawn as a solid slab
        m.quad(-90f, 0f, -70f, 90f, 0f, -70f, 90f, -25f, -70f, -90f, -25f, -70f, 0x8A7C68)   // cliff face
        m.ground(-600f, -600f, 600f, -70f, -25f, 0x2F7FA8, emit = 0.1f)                       // sea
        m.hills(-90f, 70f, 90f, 200f, 8, 10f, 0x6FA94E, 0x5E9A43, 3)

        // Aisle, petals
        m.ground(-0.9f, -31f, 0.9f, 12f, 0.015f, 0xB0182A)
        for (i in 0 until 40) {
            val zz = 11f - i * 1.05f
            m.sphere(-1.05f, 0.05f, zz, 0.07f, if (i % 2 == 0) 0xF6C1D1 else 0xFFFFFF)
            m.sphere(1.05f, 0.05f, zz + 0.5f, 0.07f, if (i % 2 == 0) 0xFFFFFF else 0xF6C1D1)
        }
        // Chairs + seated guests
        val shirts = intArrayOf(0x3D5A80, 0xEE6C4D, 0x98C1D9, 0x293241, 0xE0FBFC, 0xB56576)
        for (row in 0 until 10) {
            val zz = 6f - row * 2f
            for (side in floatArrayOf(-1f, 1f)) {
                for (s in 0 until 5) {
                    val x = side * (1.5f + s * 0.6f)
                    m.chair(x, zz, 0f)
                    if ((row * 7 + s * 3 + side.toInt()) % 3 != 0) m.person(x, zz - 0.05f, 0f, shirts[(row + s) % shirts.size], seated = true)
                }
                val xa = side * 1.25f; val xb = side * (1.25f + 5 * 0.6f)
                k.col(xa, 0f, zz - 0.3f, xb, 1.45f, zz + 0.3f)
            }
        }
        // Floral arch + couple
        for (side in floatArrayOf(-1.75f, 1.75f)) k.solid(side, 0f, -32f, 0.25f, 2.2f, 0.25f, 0xFFFFFF)
        k.arch(0f, -32f, 2.2f, 1.6f, 0.28f, 0.3f, 0xF7F2EA, segs = 10)
        for (i in 0..14) {
            val a = PIf * i / 14
            m.sphere(cos(a) * 1.75f, 2.2f + sin(a) * 1.75f, -31.8f, 0.2f, if (i % 3 == 0) 0xF06A8C else if (i % 3 == 1) 0xFFFFFF else 0xF8C8DC)
        }
        k.gap(-1.5f, 0f, -32.4f, 1.5f, 3.6f, -31.6f, "Floral arch", 2)
        m.bride(-0.45f, -29.5f, 180f); m.person(0.45f, -29.5f, 180f, 0x1B1B1B, 0x1B1B1B)
        m.box(0.45f, 1.3f, -29.6f, 0.12f, 0.08f, 0.02f, 0xFFFFFF)
        k.col(-0.9f, 0f, -30f, 0.9f, 1.8f, -29f)

        // String lights between poles
        val poles = floatArrayOf(10f, 0f, -10f, -20f)
        for (pz in poles) for (side in floatArrayOf(-7f, 7f)) k.solid(side, 0f, pz, 0.15f, 4.6f, 0.15f, 0x5B4636)
        for (pz in poles) for (i in 0..24) {
            val f = i / 24f; val x = -7f + 14f * f; val y = 4.4f - 1.1f * sin(PIf * f)
            m.box(x, y, pz, 0.09f, 0.11f, 0.09f, 0xFFE7A0, emit = 1f)
        }
        for (side in floatArrayOf(-7f, 7f)) for (j in 0 until 3) for (i in 0..12) {
            val f = i / 12f; val zz = poles[j] - 10f * f; val y = 4.4f - 0.8f * sin(PIf * f)
            m.box(side, y, zz, 0.09f, 0.11f, 0.09f, 0xFFE7A0, emit = 1f)
        }
        // Reception tables
        for (tx in 0..2) for (tz in 0..2) {
            val x = 16f + tx * 5f; val zz = -6f + tz * 5f
            m.prism(x, 0f, zz, 0.95f, 0.75f, 8, 0xFFFFFF)
            m.sphere(x, 0.95f, zz, 0.22f, 0xF06A8C)
            m.box(x, 0.75f, zz, 0.06f, 0.4f, 0.06f, 0xFFF3C4, emit = 1f)
            for (c in 0 until 6) {
                val a = 2 * PIf * c / 6
                m.chair(x + cos(a) * 1.3f, zz + sin(a) * 1.3f, 90f - Math.toDegrees(a.toDouble()).toFloat(), 0xD9C7A3)
            }
            k.col(x - 1.6f, 0f, zz - 1.6f, x + 1.6f, 1.0f, zz + 1.6f)
        }
        k.crowd(22f, 12f, 3f, 16, 7, 180f)
        k.crowd(30f, -14f, 2.5f, 10, 9, 90f)
        // Gazebo
        val gx = -20f; val gz = -6f
        for (i in 0 until 6) { val a = 2 * PIf * i / 6; k.pillar(gx + cos(a) * 3f, gz + sin(a) * 3f, 0.2f, 3f, 0xF4F1EA) }
        m.prism(gx, 3f, gz, 3.6f, 1.6f, 6, 0xE9E2D3, topRadius = 0f)
        m.prism(gx, 0f, gz, 3.3f, 0.2f, 6, 0xD8CDB8)
        k.col(gx - 3.6f, 3f, gz - 3.6f, gx + 3.6f, 4.6f, gz + 3.6f)
        // Hedges and trees framing the venue
        for (i in 0 until 12) { k.solid(-11f, 0f, 12f - i * 3.6f, 1f, 1.2f, 3f, 0x2E6B34); k.solid(11f, 0f, 12f - i * 3.6f, 1f, 1.2f, 3f, 0x2E6B34) }
        for (i in 0 until 8) { k.tree(-30f + i * 8.5f, 30f, 8f + i % 3); k.tree(-40f, -50f + i * 10f, 7f) }
        return k.finish(Scenario.WEDDING, floatArrayOf(0f, 1.6f, 18f, 0f), DAY)
    }

    // ------------------------------------------------------------------ Luxury real estate one-take
    private fun realEstate(): SceneData {
        val k = Kit(); val m = k.m
        k.floorY = -30f
        val wall = 0xF2EEE6; val wall2 = 0xE4DED2; val floorC = 0xC9B59A; val dark = 0x2B2B2E
        // Terrace platform and drop to the sea
        m.ground(-16f, -20f, 16f, 22f, 0f, 0xD9D2C5)
        m.ground(-60f, 22f, 60f, 70f, 0f, 0x6FA055)
        k.col(-60f, -30f, -20f, 60f, 0f, 70f)
        m.quad(-60f, 0f, -20f, 60f, 0f, -20f, 60f, -30f, -20f, -60f, -30f, -20f, 0x8F8576)
        m.ground(-600f, -600f, 600f, -20f, -30f, 0x2F7FA8, emit = 0.1f)
        m.ground(-3f, 6f, 3f, 22f, 0.01f, 0x9E9E9E)   // driveway

        // Floors and ceilings
        m.ground(-10f, -8f, 10f, 6f, 0.02f, floorC)
        k.solidMM(-3f, 3.2f, 0f, 3f, 3.45f, 6f, wall2)              // foyer ceiling
        // Upstairs slab with spiral-stair hole x -8..-5, z -5..-2
        k.solidMM(-10f, 3.2f, -2f, 10f, 3.45f, 0f, wall2)
        k.solidMM(-10f, 3.2f, -8f, 10f, 3.45f, -5f, wall2)
        k.solidMM(-10f, 3.2f, -5f, -8f, 3.45f, -2f, wall2)
        k.solidMM(-5f, 3.2f, -5f, 10f, 3.45f, -2f, wall2)
        m.ground(-10f, -8f, 10f, 0f, 3.46f, 0xBFA888)
        k.solidMM(-10.2f, 6.4f, -8.2f, 10.2f, 6.7f, 0.2f, 0xEDEAE4)  // roof
        k.gap(-8f, 2.9f, -5f, -5f, 3.75f, -2f, "Stair hole", 1)

        // Ground floor walls (openings: from, to, bottom, top)
        k.wallX(6f, -3f, 3f, 0f, 3.2f, listOf(floatArrayOf(-0.6f, 0.6f, 0f, 2.3f)), wall)
        k.gap(-0.6f, 0f, 5.6f, 0.6f, 2.3f, 6.4f, "Front door", 2)
        k.wallZ(-3f, 0f, 6f, 0f, 3.2f, emptyList(), wall); k.wallZ(3f, 0f, 6f, 0f, 3.2f, emptyList(), wall)
        k.wallX(0f, -10f, 10f, 0f, 3.2f, listOf(floatArrayOf(-1f, 1f, 0f, 2.4f)), wall)
        k.gap(-1f, 0f, -0.4f, 1f, 2.4f, 0.4f, "Foyer doorway", 2)
        k.wallZ(-10f, -8f, 0f, 0f, 3.2f, listOf(floatArrayOf(-6f, -3f, 1f, 2.4f)), wall)
        k.wallZ(10f, -8f, 0f, 0f, 3.2f, emptyList(), wall)
        k.wallZ(2f, -8f, 0f, 0f, 3.2f, listOf(floatArrayOf(-5f, -2f, 0f, 2.4f)), wall2)
        k.gap(1.6f, 0f, -5f, 2.4f, 2.4f, -2f, "Kitchen doorway", 0)
        k.wallX(-8f, -10f, 10f, 0f, 3.2f, listOf(floatArrayOf(-6f, 6f, 0f, 2.8f)), wall)
        k.gap(-6f, 0f, -8.4f, 6f, 2.8f, -7.6f, "Terrace doors", 2)
        // Upstairs walls
        k.wallX(0f, -10f, 10f, 3.45f, 6.4f, listOf(floatArrayOf(-2f, 2f, 4.3f, 5.6f)), wall)
        k.wallZ(-10f, -8f, 0f, 3.45f, 6.4f, emptyList(), wall); k.wallZ(10f, -8f, 0f, 3.45f, 6.4f, emptyList(), wall)
        k.wallX(-8f, -10f, 10f, 3.45f, 6.4f, listOf(floatArrayOf(-4f, 4f, 3.45f, 6.0f)), wall)
        k.gap(-4f, 3.45f, -8.4f, 4f, 6.0f, -7.6f, "Balcony door", 2)
        // Balcony with glass rail
        k.solidMM(-5f, 3.2f, -11f, 5f, 3.45f, -8f, wall2)
        k.solidMM(-5f, 3.45f, -11.05f, 5f, 4.45f, -10.95f, 0x9FD7E6)
        k.solidMM(-5.05f, 3.45f, -11f, -4.95f, 4.45f, -8f, 0x9FD7E6)
        k.solidMM(4.95f, 3.45f, -11f, 5.05f, 4.45f, -8f, 0x9FD7E6)

        // Spiral staircase around (-6.5, -3.5)
        val scx = -6.5f; val scz = -3.5f
        k.pillar(scx, scz, 0.12f, 3.45f, dark, 6)
        for (i in 0 until 14) {
            val a = i * 25f; val y = (i + 1) * 3.45f / 14f - 0.06f
            m.at(scx, y, scz, a) { m.box(0.65f, 0f, 0f, 1.1f, 0.06f, 0.36f, 0x8A6A4A) }
            val r = Math.toRadians(a.toDouble())
            val ex = scx + (cos(r) * 1.2).toFloat(); val ez = scz - (sin(r) * 1.2).toFloat()
            k.col(min(scx, ex) - 0.18f, y, min(scz, ez) - 0.18f, max(scx, ex) + 0.18f, y + 0.06f, max(scz, ez) + 0.18f)
        }

        // Living room
        m.ground(-8f, -7f, -1f, -1.5f, 0.03f, 0xE8E0D0)
        k.solidMM(-9.6f, 0f, -7f, -8.7f, 0.85f, -2.5f, 0x5B6B7A)   // sofa
        k.solidMM(-8.7f, 0f, -7f, -5.5f, 0.85f, -6.2f, 0x5B6B7A)
        k.solid(-6f, 0f, -4.5f, 1.4f, 0.4f, 0.8f, 0x6B4A2E)         // coffee table
        k.solidMM(1.7f, 0.6f, -7.4f, 1.85f, 2.0f, -5.6f, 0x111418)   // TV on the partition wall
        m.boxMinMax(1.68f, 0.7f, -7.3f, 1.69f, 1.9f, -5.7f, 0x3A6EA5, emit = 0.8f)
        // Kitchen + island with pendant lights (gap between island and pendants)
        k.solidMM(9.2f, 0f, -7.8f, 9.9f, 0.95f, -0.5f, 0xEDEDED)
        k.solidMM(9.4f, 1.6f, -7.8f, 9.9f, 2.5f, -0.5f, 0xBDB5A8)
        k.solid(6f, 0f, -4f, 1.1f, 0.95f, 3f, 0x2E3A46)
        m.box(6f, 0.95f, -4f, 1.2f, 0.05f, 3.1f, 0xF5F5F5)
        for (pz in floatArrayOf(-5f, -4f, -3f)) {
            m.box(6f, 2.1f, pz, 0.02f, 1.1f, 0.02f, dark)
            k.solid(6f, 2.0f, pz, 0.35f, 0.18f, 0.35f, 0xFFE3A0, emit = 1f)
        }
        k.gap(5.4f, 1.0f, -5.6f, 6.6f, 2.0f, -2.4f, "Kitchen island", 0)
        // Upstairs bedroom
        k.solid(5f, 3.45f, -4f, 2.2f, 0.6f, 2.4f, 0xF4F4F4)
        m.box(5f, 4.05f, -5f, 2.0f, 0.15f, 0.5f, 0xB9C8D8)
        k.solid(5f, 3.45f, -2.5f, 2.4f, 1.4f, 0.15f, 0x6B4A2E)
        // Ceiling lights + art
        for (x in floatArrayOf(-6f, -2f, 5f)) for (zz in floatArrayOf(-2f, -6f)) m.box(x, 3.12f, zz, 0.6f, 0.06f, 0.6f, 0xFFF4D6, emit = 1f)
        m.boxMinMax(-9.89f, 1.2f, -2f, -9.88f, 2.3f, -0.5f, 0xE07A5F, emit = 0.4f)
        m.boxMinMax(-2.9f, 1.2f, 5.88f, -1.5f, 2.2f, 5.89f, 0x3D5A80, emit = 0.4f)
        // Terrace: infinity pool, loungers, palms
        m.ground(-8f, -19f, 8f, -12.5f, 0.03f, 0x38B6D6, emit = 0.25f)
        k.solidMM(-8.3f, 0f, -12.5f, 8.3f, 0.15f, -12.2f, 0xE8E2D6)
        k.solidMM(-8.3f, 0f, -19.2f, -8f, 0.15f, -12.5f, 0xE8E2D6)
        k.solidMM(8f, 0f, -19.2f, 8.3f, 0.15f, -12.5f, 0xE8E2D6)
        for (i in 0 until 4) {
            val x = -9f + i * 2.4f
            k.solidMM(x, 0f, -11.5f, x + 0.7f, 0.4f, -9.6f, 0xFFFFFF)
            m.prism(x + 0.35f, 0f, -9.0f, 0.03f, 2.1f, 4, dark)
            m.prism(x + 0.35f, 2.0f, -9.0f, 1.1f, 0.35f, 8, 0xF2E3C6, topRadius = 0f)
        }
        k.palm(-13f, -14f, 6f, 0.8f); k.palm(13f, -14f, 6.5f, -0.9f); k.palm(-12f, 10f, 6f, 0.5f); k.palm(12f, 10f, 5.5f, -0.6f)
        m.hills(-300f, 80f, 300f, 400f, 10, 30f, 0x5E8F48, 0x6FA055, 5)
        return k.finish(Scenario.REAL_ESTATE, floatArrayOf(0f, 1.5f, 16f, 0f), DAY)
    }

    // ------------------------------------------------------------------ Concert / festival stage (night)
    private fun concert(): SceneData {
        val k = Kit(); val m = k.m
        m.ground(-200f, -200f, 200f, 200f, 0f, 0x2E3B26)
        k.scenery(180f, 31, 12, rock = 0x1E2330, green = 0x232B22)
        // Stage deck
        k.solidMM(-12f, 0f, -36f, 12f, 1.6f, -26f, 0x22252B)
        m.box(0f, 1.6f, -26.2f, 24f, 0.04f, 0.3f, 0xFF3B8A, emit = 1f)
        // Truss towers and top beams
        val truss = 0x9AA0A8
        for (tx in floatArrayOf(-12f, 12f)) for (tz in floatArrayOf(-26f, -36f)) {
            for (ox in floatArrayOf(-0.25f, 0.25f)) for (oz in floatArrayOf(-0.25f, 0.25f)) m.box(tx + ox, 0f, tz + oz, 0.07f, 9.5f, 0.07f, truss)
            var y = 0.5f
            while (y < 9.5f) { m.box(tx, y, tz, 0.55f, 0.05f, 0.55f, truss); y += 1f }
            k.col(tx - 0.3f, 0f, tz - 0.3f, tx + 0.3f, 9.5f, tz + 0.3f)
        }
        for (tz in floatArrayOf(-26f, -36f)) { k.solidMM(-12f, 9.2f, tz - 0.3f, 12f, 9.8f, tz + 0.3f, truss) }
        for (tx in floatArrayOf(-12f, 12f)) { k.solidMM(tx - 0.3f, 9.2f, -36f, tx + 0.3f, 9.8f, -26f, truss) }
        k.gap(-11.7f, 1.6f, -26.6f, 11.7f, 9.2f, -25.4f, "Stage dive-in", 2)
        // LED wall
        k.col(-9f, 1.6f, -35.7f, 9f, 8.6f, -35.3f)
        val led = intArrayOf(0x6A00F4, 0x2DE2FF, 0xFF2D95, 0xB5179E, 0x3A0CA3)
        for (ix in 0 until 12) for (iy in 0 until 5) {
            val x0 = -9f + ix * 1.5f; val y0 = 1.6f + iy * 1.4f
            m.boxMinMax(x0 + 0.03f, y0 + 0.03f, -35.6f, x0 + 1.47f, y0 + 1.37f, -35.4f, led[(ix + iy * 2) % led.size], emit = 1f)
        }
        // Speaker stacks
        for (sx in floatArrayOf(-14f, 14f)) k.solid(sx, 0f, -28f, 2f, 4.5f, 2f, 0x15171C)
        // Crowd barrier and audience clusters
        k.solidMM(-14f, 0f, -22.1f, 14f, 1.1f, -21.9f, 0xB9C0C8)
        k.crowd(-8f, -16f, 3f, 26, 1, 180f, phones = true)
        k.crowd(0f, -15f, 3.5f, 32, 2, 180f, phones = true)
        k.crowd(8f, -16f, 3f, 26, 3, 180f, phones = true)
        k.crowd(-5f, -5f, 3f, 22, 4, 180f, phones = true)
        k.crowd(6f, -4f, 3f, 22, 5, 180f, phones = true)
        k.crowd(0f, 6f, 3f, 20, 6, 180f, phones = true)
        // Front-of-house tent and delay towers
        k.solid(0f, 0f, 16f, 5f, 2.6f, 4f, 0x1E222A)
        m.prism(0f, 2.6f, 16f, 3.6f, 1.2f, 4, 0xEDEDED, topRadius = 0f)
        for (sx in floatArrayOf(-16f, 16f)) {
            k.solid(sx, 0f, 0f, 0.6f, 8f, 0.6f, truss)
            m.box(sx, 8f, 0f, 1.2f, 0.6f, 0.6f, 0xFFFFFF, emit = 1f)
        }
        // Sweeping spotlight beams (additive glow)
        val beamColors = intArrayOf(0xFF2D95, 0x2DE2FF, 0xFFFFFF, 0xB5179E, 0x2DE2FF, 0xFF2D95)
        for (i in 0 until 6) {
            val bx = -10f + i * 4f; val bz = if (i % 2 == 0) -26f else -36f
            k.dynamic(glow = true, build = { prism(0f, -14f, 0f, 2.2f, 14f, 8, beamColors[i], topRadius = 0.15f, emit = 1f) }) { t, p, _ ->
                p.x = bx; p.y = 9.2f; p.z = bz
                p.yaw = t * 40f + i * 60f; p.tilt = 28f + 12f * sin(t * 0.7f + i)
            }
            m.box(bx, 8.9f, bz, 0.5f, 0.3f, 0.5f, 0xFFFFFF, emit = 1f)
        }
        // Pyro bursts on the stage front
        for (i in 0 until 4) {
            val px = -9f + i * 6f
            k.dynamic(glow = true, build = { prism(0f, 0f, 0f, 0.5f, 1f, 6, 0xFF8A20, topRadius = 0f, emit = 1f) }) { t, p, _ ->
                val ph = (t * 0.5f + i * 0.25f) % 2f
                p.visible = ph < 0.5f
                p.x = px; p.y = 1.6f; p.z = -26.6f
                val h = if (ph < 0.5f) sin(ph / 0.5f * PIf) * 6f else 0f
                p.sy = max(h, 0.01f); p.sx = 0.6f + h * 0.08f; p.sz = p.sx
            }
        }
        return k.finish(Scenario.CONCERT, floatArrayOf(0f, 4f, 26f, 0f), NIGHT)
    }

    // ------------------------------------------------------------------ Skatepark / action sports
    /** Quarter pipe: flat edge at local z=0, rising toward local -z to height R, plus a deck. yawQ = quarter turns. */
    private fun quarterPipe(k: Kit, cx: Float, cz: Float, yawQ: Int, width: Float, r: Float, deck: Float) {
        val m = k.m; val segs = 6; val hw = width / 2
        val conc = 0xB4B0A8; val conc2 = 0xA19D95
        m.at(cx, 0f, cz, yawQ * 90f) {
            for (i in 0 until segs) {
                val a0 = PIf / 2 * i / segs; val a1 = PIf / 2 * (i + 1) / segs
                val z0 = -r * sin(a0); val y0 = r - r * cos(a0); val z1 = -r * sin(a1); val y1 = r - r * cos(a1)
                m.quad(-hw, y0, z0, hw, y0, z0, hw, y1, z1, -hw, y1, z1, if (i % 2 == 0) conc else conc2)
                for (sx in floatArrayOf(-hw, hw)) m.quad(sx, 0f, z0, sx, y0, z0, sx, y1, z1, sx, 0f, z1, 0x8E8A82)
            }
            if (deck > 0f) {
                m.quad(-hw, r, -r, hw, r, -r, hw, r, -r - deck, -hw, r, -r - deck, 0x9C9890)
                m.quad(-hw, 0f, -r - deck, hw, 0f, -r - deck, hw, r, -r - deck, -hw, r, -r - deck, 0x8E8A82)
                for (sx in floatArrayOf(-hw, hw)) m.quad(sx, 0f, -r, sx, r, -r, sx, r, -r - deck, sx, 0f, -r - deck, 0x8E8A82)
                m.box(0f, r, -r, width, 0.08f, 0.1f, 0x5A6068)   // coping
            }
        }
        // Colliders: stepped boxes under the curve, rotated by quarter turns
        fun addLocal(x0: Float, z0: Float, x1: Float, z1: Float, top: Float) {
            fun rot(x: Float, z: Float): FloatArray = when (((yawQ % 4) + 4) % 4) {
                0 -> floatArrayOf(x, z); 1 -> floatArrayOf(z, -x); 2 -> floatArrayOf(-x, -z); else -> floatArrayOf(-z, x)
            }
            val a = rot(x0, z0); val b = rot(x1, z1)
            k.col(cx + a[0], 0f, cz + a[1], cx + b[0], top, cz + b[1])
        }
        val steps = 5
        for (i in 1..steps) {
            val a = PIf / 2 * i / steps; val aPrev = PIf / 2 * (i - 1) / steps
            val zNear = -r * sin(aPrev); val top = r - r * cos((a + aPrev) / 2)
            addLocal(-hw, -r - deck, hw, zNear, top)
        }
        if (deck > 0f) addLocal(-hw, -r - deck, hw, -r, r)
    }

    private fun skatepark(): SceneData {
        val k = Kit(); val m = k.m
        m.ground(-200f, -200f, 200f, 200f, 0f, 0x6FA055)
        m.ground(-30f, -40f, 30f, 20f, 0.01f, 0xA6A29A)
        k.scenery(220f, 41, 12)
        val r = 3f
        // Half-pipe
        quarterPipe(k, 0f, -28f, 0, 8f, r, 2f)
        quarterPipe(k, 0f, -24f, 2, 8f, r, 2f)
        // Spine
        quarterPipe(k, 16f, -6f, 0, 6f, r, 0f)
        quarterPipe(k, 16f, -12f, 2, 6f, r, 0f)
        // Bowl (four quarter pipes around a square)
        val bx = -18f; val bz = -14f; val f = 2f
        quarterPipe(k, bx, bz - f, 0, 2 * f, 2.2f, 1f)
        quarterPipe(k, bx, bz + f, 2, 2 * f, 2.2f, 1f)
        quarterPipe(k, bx + f, bz, 3, 2 * f, 2.2f, 1f)
        quarterPipe(k, bx - f, bz, 1, 2 * f, 2.2f, 1f)
        // Rails, ledges, kicker
        for (i in 0..1) {
            val z = 4f + i * 5f
            k.solidMM(-6f, 0.45f, z - 0.04f, 2f, 0.55f, z + 0.04f, 0xD7DCE2)
            k.solid(-5.5f, 0f, z, 0.08f, 0.45f, 0.08f, 0x555555); k.solid(1.5f, 0f, z, 0.08f, 0.45f, 0.08f, 0x555555)
        }
        k.solidMM(8f, 0f, 2f, 14f, 0.6f, 4f, 0x9C9890)
        m.quad(-23f, 0f, 8f, -17f, 0f, 8f, -17f, 1.2f, 5f, -23f, 1.2f, 5f, 0xB4B0A8)
        m.quad(-23f, 1.2f, 5f, -17f, 1.2f, 5f, -17f, 0f, 5f, -23f, 0f, 5f, 0x8E8A82)
        k.col(-23f, 0f, 5f, -17f, 0.6f, 6.5f)
        // Spectators and trees
        k.crowd(26f, -20f, 2.5f, 12, 13, -90f)
        k.crowd(-28f, 6f, 2.5f, 10, 14, 90f)
        for (i in 0 until 10) { k.tree(-34f + i * 7.5f, 26f, 7f); k.tree(36f, 18f - i * 6f, 8f) }
        // Light poles
        for (p in listOf(floatArrayOf(-28f, -36f), floatArrayOf(28f, -36f), floatArrayOf(-28f, 16f), floatArrayOf(28f, 16f))) {
            k.solid(p[0], 0f, p[1], 0.3f, 10f, 0.3f, 0x555A60)
            m.box(p[0], 10f, p[1], 1.4f, 0.4f, 0.8f, 0xFFF6D8, emit = 1f)
        }
        // Animated riders
        val board: LowPolyMeshBuilder.() -> Unit = {
            box(0f, 0.08f, 0f, 0.22f, 0.04f, 0.8f, 0x2B2B2B)
            for (sz in floatArrayOf(-0.28f, 0.28f)) box(0f, 0f, sz, 0.2f, 0.08f, 0.08f, 0xF0C419)
        }
        k.dynamic(build = { board(this); person(0f, 0f, 90f, 0xE63946, y = 0.12f) }) { t, p, _ ->
            val total = 2f + r * PIf / 2
            val s = sin(t * 1.4f) * (total - 0.3f)
            val sign = Math.signum(s); val a = (abs(s) - 2f) / r
            if (abs(s) <= 2f) { p.z = -26f + s; p.y = 0f; p.tilt = 0f }
            else { p.z = -26f + sign * (2f + r * sin(a)); p.y = r * (1f - cos(a)); p.tilt = -sign * Math.toDegrees(a.toDouble()).toFloat() }
            p.x = 1.5f; p.yaw = 0f
        }
        k.dynamic(build = { board(this); person(0f, 0f, 90f, 0x2A9D8F, y = 0.12f) }) { t, p, _ ->
            val a = t * 1.1f
            p.x = bx + cos(a) * 1.4f; p.z = bz + sin(a) * 1.4f; p.y = 0f
            p.yaw = -Math.toDegrees(a.toDouble()).toFloat()
        }
        k.dynamic(build = {
            // BMX: frame, wheels, rider
            for (sz in floatArrayOf(-0.5f, 0.5f)) {
                for (j in 0 until 8) {
                    val a0 = 2 * PIf * j / 8; val a1 = 2 * PIf * (j + 1) / 8
                    tri(0f, 0.33f, sz, 0f, 0.33f + sin(a0) * 0.33f, sz + cos(a0) * 0.33f, 0f, 0.33f + sin(a1) * 0.33f, sz + cos(a1) * 0.33f, 0x1A1A1A)
                }
            }
            box(0f, 0.35f, 0f, 0.06f, 0.35f, 1.0f, 0x3A86FF)
            person(0f, -0.2f, 0f, 0xFFB703, y = 0.35f)
        }) { t, p, _ ->
            val period = 7f; val u = (t % period) / period
            p.x = -20f; p.z = 16f - u * 26f
            val jump = (p.z - 6.5f)
            p.y = if (jump in -4f..0f) 0.6f + (-jump) * (4f + jump) * 0.35f else if (p.z in 5f..8f) (8f - p.z) / 3f * 1.2f else 0f
            p.yaw = 0f
        }
        return k.finish(Scenario.SKATEPARK, floatArrayOf(0f, 2f, 14f, 0f), DAY)
    }

    // ------------------------------------------------------------------ Beachfront resort & marina (golden hour)
    private fun yacht(m: LowPolyMeshBuilder, len: Float) {
        val w = len * 0.28f
        m.box(0f, 0f, len * 0.08f, w, 1.2f, len * 0.84f, 0xF4F4F4)
        m.tri(-w / 2, 0f, -len * 0.34f, w / 2, 0f, -len * 0.34f, 0f, 1.2f, -len * 0.5f, 0xF4F4F4)
        m.tri(-w / 2, 0f, -len * 0.34f, 0f, 1.2f, -len * 0.5f, -w / 2, 1.2f, -len * 0.34f, 0xEAEAEA)
        m.tri(w / 2, 0f, -len * 0.34f, w / 2, 1.2f, -len * 0.34f, 0f, 1.2f, -len * 0.5f, 0xEAEAEA)
        m.tri(-w / 2, 1.2f, -len * 0.34f, w / 2, 1.2f, -len * 0.34f, 0f, 1.2f, -len * 0.5f, 0xD9CBB0)
        m.box(0f, 0.55f, len * 0.08f, w + 0.02f, 0.15f, len * 0.84f, 0x1D3557)
        m.box(0f, 1.2f, len * 0.12f, w * 0.75f, 1.0f, len * 0.45f, 0xFFFFFF)
        m.box(0f, 1.6f, len * 0.12f, w * 0.77f, 0.35f, len * 0.46f, 0x223040)
        m.box(0f, 2.2f, len * 0.18f, w * 0.55f, 0.7f, len * 0.25f, 0xFFFFFF)
    }

    private fun resort(): SceneData {
        val k = Kit(); val m = k.m
        m.ground(-400f, 0f, 400f, 300f, 0f, 0xE8D3A2)                    // sand
        m.ground(-400f, 40f, 400f, 300f, 0.01f, 0x7FA65A)                // grass behind the beach
        m.ground(-600f, -600f, 600f, 0f, 0.02f, 0x2F7FA8, emit = 0.6f)   // sea
        k.g.sphere(-260f, 40f, -420f, 38f, 0xFFD27A, emit = 1f, seg = 10, rings = 6)  // low sun
        // Pier with pilings (under-pier gaps)
        k.solidMM(-2f, 2.2f, -60f, 2f, 2.45f, 2f, 0x9A7652)
        var pz = 0f
        while (pz >= -60f) {
            for (sx in floatArrayOf(-1.8f, 1.8f)) k.pillar(sx, pz, 0.16f, 2.2f, 0x6B4E33, 6)
            m.box(-1.95f, 2.45f, pz, 0.08f, 1f, 0.08f, 0x6B4E33); m.box(1.95f, 2.45f, pz, 0.08f, 1f, 0.08f, 0x6B4E33)
            pz -= 3f
        }
        m.boxMinMax(-2f, 3.3f, -60f, -1.92f, 3.4f, 2f, 0x6B4E33); m.boxMinMax(1.92f, 3.3f, -60f, 2f, 3.4f, 2f, 0x6B4E33)
        for (gz in floatArrayOf(-10.5f, -25.5f, -40.5f, -55.5f)) k.gap(-1.6f, 0f, gz - 0.3f, 1.6f, 2.15f, gz + 0.3f, "Under pier", 2)
        m.box(0f, 2.45f, -58f, 0.15f, 3f, 0.15f, 0x444444)
        m.box(0f, 5.4f, -58f, 0.3f, 0.3f, 0.3f, 0xFFE7A0, emit = 1f)
        // Marina docks + yachts
        k.solidMM(2f, 0f, -31f, 40f, 0.5f, -29f, 0xB08A5E)
        val lens = floatArrayOf(14f, 18f, 12f, 16f)
        for (i in lens.indices) {
            val x = 8f + i * 8.5f; val side = if (i % 2 == 0) -1f else 1f
            val cz = -30f + side * (lens[i] * 0.5f + 1.5f)
            m.at(x, 0f, cz, if (side < 0) 0f else 180f) { yacht(m, lens[i]) }
            val w = lens[i] * 0.28f
            k.col(x - w / 2, 0f, cz - lens[i] / 2, x + w / 2, 2.9f, cz + lens[i] / 2)
        }
        // Palm alley along the path to the resort
        m.ground(-34f, 2f, -26f, 70f, 0.02f, 0xCDBA90)
        for (i in 0 until 10) {
            val z = 8f + i * 6f
            k.palm(-36f, z, 7f + (i % 3), 0.9f); k.palm(-24f, z + 3f, 7.5f + (i % 2), -0.9f)
        }
        // Cabanas, loungers, umbrellas
        for (i in 0 until 5) {
            val x = 12f + i * 6f; val z = 9f
            for (ox in floatArrayOf(-1.3f, 1.3f)) for (oz in floatArrayOf(-1.3f, 1.3f)) k.pillar(x + ox, z + oz, 0.08f, 2.6f, 0xFFFFFF, 4)
            k.solidMM(x - 1.5f, 2.6f, z - 1.5f, x + 1.5f, 2.8f, z + 1.5f, 0xF7F2E8)
            m.boxMinMax(x - 1.45f, 0.6f, z + 1.3f, x + 1.45f, 2.6f, z + 1.35f, 0xEFE5D2)
            m.box(x, 0f, z, 1.6f, 0.45f, 1.9f, 0x2A9D8F)
        }
        for (i in 0 until 8) {
            val x = -16f + i * 4f; val z = 18f
            m.prism(x, 0f, z, 0.03f, 2.2f, 4, 0x555555)
            m.prism(x, 2.0f, z, 1.3f, 0.45f, 8, if (i % 2 == 0) 0xE76F51 else 0xF4A261, topRadius = 0f)
            m.box(x + 0.8f, 0f, z + 0.5f, 0.6f, 0.35f, 1.8f, 0xFFFFFF)
        }
        // Resort building
        for (b in 0 until 3) {
            val x = -10f + b * 22f
            k.solidMM(x - 9f, 0f, 48f, x + 9f, 12f + b * 3f, 60f, 0xF1E3CC)
            for (fl in 0 until 4 + b) {
                m.boxMinMax(x - 9f, 1.5f + fl * 3f, 47.4f, x + 9f, 1.7f + fl * 3f, 48f, 0xFFFFFF)
                for (wi in 0 until 6) m.boxMinMax(x - 8f + wi * 2.8f, 2.0f + fl * 3f, 47.95f, x - 6.6f + wi * 2.8f, 3.6f + fl * 3f, 47.96f,
                    if ((wi + fl) % 3 == 0) 0xFFD08A else 0x31506B, emit = if ((wi + fl) % 3 == 0) 0.8f else 0f)
            }
        }
        m.ground(-14f, 30f, 14f, 42f, 0.03f, 0x38B6D6, emit = 0.25f)
        return k.finish(Scenario.RESORT, floatArrayOf(0f, 6f, 30f, 0f), GOLDEN)
    }

    // ------------------------------------------------------------------ Freestyle & gate arena (neon night)
    private fun arena(): SceneData {
        val k = Kit(); val m = k.m
        m.ground(-150f, -150f, 150f, 150f, 0f, 0x0D1117)
        var gl = -150f
        while (gl <= 150f) {
            m.ground(gl - 0.05f, -150f, gl + 0.05f, 150f, 0.01f, 0x0E3A66, emit = 0.7f)
            m.ground(-150f, gl - 0.05f, 150f, gl + 0.05f, 0.01f, 0x0E3A66, emit = 0.7f)
            gl += 10f
        }
        val neon = intArrayOf(0xFF2D95, 0x2DE2FF, 0xFFE02D, 0x7CFF4F)
        // Gate list: x, y(bottom), z, facing (0 = fly along Z, 1 = fly along X)
        val gates = listOf(
            floatArrayOf(0f, 0f, -20f, 0f), floatArrayOf(8f, 1.5f, -40f, 0f), floatArrayOf(22f, 0f, -55f, 1f),
            floatArrayOf(40f, 3f, -55f, 1f), floatArrayOf(55f, 0f, -35f, 0f), floatArrayOf(55f, 0f, -5f, 0f),
            floatArrayOf(35f, 1f, 15f, 1f), floatArrayOf(10f, 0f, 25f, 1f), floatArrayOf(-15f, 2f, 15f, 0f),
            floatArrayOf(-20f, 0f, -10f, 0f),
        )
        val gw = 2.5f; val gh = 2.5f; val bar = 0.25f
        for ((i, gt) in gates.withIndex()) {
            val x = gt[0]; val y = gt[1]; val z = gt[2]; val col = neon[i % neon.size]
            if (gt[3] == 0f) {
                m.gateFrame(x, y, z, gw, gh, bar, col, 1f)
                k.col(x - gw / 2 - bar, y, z - bar / 2, x - gw / 2, y + gh + bar, z + bar / 2)
                k.col(x + gw / 2, y, z - bar / 2, x + gw / 2 + bar, y + gh + bar, z + bar / 2)
                k.col(x - gw / 2 - bar, y + gh, z - bar / 2, x + gw / 2 + bar, y + gh + bar, z + bar / 2)
                if (y > 0.01f) { k.col(x - gw / 2 - bar, y - bar, z - bar / 2, x + gw / 2 + bar, y, z + bar / 2); m.box(x, 0f, z, 0.3f, y - bar, 0.3f, 0x30343C) }
                k.gap(x - gw / 2, y, z - 0.4f, x + gw / 2, y + gh, z + 0.4f, "Gate ${i + 1}", 2)
            } else {
                m.at(x, 0f, z, 90f) { m.gateFrame(0f, y, 0f, gw, gh, bar, col, 1f) }
                k.col(x - bar / 2, y, z - gw / 2 - bar, x + bar / 2, y + gh + bar, z - gw / 2)
                k.col(x - bar / 2, y, z + gw / 2, x + bar / 2, y + gh + bar, z + gw / 2 + bar)
                k.col(x - bar / 2, y + gh, z - gw / 2 - bar, x + bar / 2, y + gh + bar, z + gw / 2 + bar)
                if (y > 0.01f) { k.col(x - bar / 2, y - bar, z - gw / 2 - bar, x + bar / 2, y, z + gw / 2 + bar); m.box(x, 0f, z, 0.3f, y - bar, 0.3f, 0x30343C) }
                k.gap(x - 0.4f, y, z - gw / 2, x + 0.4f, y + gh, z + gw / 2, "Gate ${i + 1}", 0)
            }
        }
        // Towers with neon bands
        val towers = listOf(floatArrayOf(-40f, -40f, 22f), floatArrayOf(30f, -25f, 16f), floatArrayOf(-35f, 35f, 18f), floatArrayOf(45f, 40f, 26f))
        for ((i, t) in towers.withIndex()) {
            k.solid(t[0], 0f, t[1], 4f, t[2], 4f, 0x1A1F2B)
            var y = 2f
            while (y < t[2]) { m.box(t[0], y, t[1], 4.05f, 0.25f, 4.05f, neon[i % neon.size], emit = 1f); y += 4f }
        }
        // Elevated power-loop gap between two towers
        k.solid(-6f, 0f, -70f, 3f, 14f, 3f, 0x1A1F2B); k.solid(6f, 0f, -70f, 3f, 14f, 3f, 0x1A1F2B)
        k.solidMM(-4.5f, 13.4f, -70.5f, 4.5f, 14f, -69.5f, 0xFF2D95, emit = 1f)
        k.solidMM(-4.5f, 10f, -70.5f, 4.5f, 10.5f, -69.5f, 0x2DE2FF, emit = 1f)
        k.gap(-4.5f, 10.5f, -70.6f, 4.5f, 13.4f, -69.4f, "Power loop", 2)
        k.gap(-4.5f, 0f, -70.6f, 4.5f, 10f, -69.4f, "Tower dive", 2)
        // Floating orbit rings (glow)
        for (i in 0 until 3) {
            k.dynamic(glow = true, build = { gateFrame(0f, 0f, 0f, 6f, 6f, 0.3f, neon[(i + 1) % 4], 1f) }) { t, p, _ ->
                p.x = -60f + i * 10f; p.y = 6f + sin(t + i) * 1.5f; p.z = -60f; p.yaw = t * 25f * (if (i % 2 == 0) 1f else -1f)
            }
        }
        k.scenery(200f, 51, 10, rock = 0x0F1420, green = 0x121828)
        return k.finish(Scenario.ARENA, floatArrayOf(0f, 1.5f, 8f, 0f), NEON)
    }
    // ------------------------------------------------------------------ Holo Gap Run (DJI Neo), from the GabrielFPV portfolio
    /** 30 gates, 11 m apart: a block wall with one window, or a neon ring. Every 10 gates the windows get tighter. */
    private fun holoGapRun(): SceneData {
        val k = Kit(); val m = k.m
        val rnd = java.util.Random(7)
        fun r(a: Float, b: Float) = a + rnd.nextFloat() * (b - a)
        val space = 11f; val count = 30; val z0 = -16f
        val endZ = z0 - (count - 1) * space - 24f
        m.ground(-60f, endZ - 60f, 60f, 40f, 0f, 0x020A06)
        k.neonGrid(-40f, endZ - 20f, 40f, 30f, 2f, 0x0F5A3A)
        k.dataWall(0f, endZ - 50f, 0f, 150f, 52f, -8f, 11)
        k.dataWall(0f, 45f, 180f, 150f, 52f, -8f, 12)
        // start pad
        k.neonRing(0f, 2.2f, 2f, 1.6f)
        k.gap(-1.1f, 1.1f, 1.6f, 1.1f, 3.3f, 2.4f, "Start", 2)

        var lastX = 0f; var lastY = 2.2f
        for (i in 0 until count) {
            val level = i / 10 + 1
            val z = z0 - i * space
            val gx = (lastX + r(-2.6f, 2.6f)).coerceIn(-3.2f, 3.2f)
            val gy = (lastY + r(-1.4f, 1.4f)).coerceIn(1.3f, 3.6f)
            lastX = gx; lastY = gy
            val label = "L$level · Gap %02d".format(i + 1)
            if (rnd.nextFloat() < 0.3f) {
                val rr = floatArrayOf(1.25f, 1.0f, 0.8f)[level - 1]
                k.neonRing(gx, gy, z, rr)
                if (gy - rr > 0.1f) k.neonBlock(gx, 0f, z, 0.5f, gy - rr - 0.15f, 0.5f)
                val h = rr * 0.66f
                k.gap(gx - h, gy - h, z - 0.4f, gx + h, gy + h, z + 0.4f, label, 2)
            } else {
                val gw = floatArrayOf(2.3f, 1.9f, 1.5f)[level - 1]
                val gh = floatArrayOf(1.6f, 1.3f, 1.05f)[level - 1]
                val d = 1.1f
                val left = gx - gw / 2; val right = gx + gw / 2; val bot = gy - gh / 2; val top = gy + gh / 2
                val hTop = top + r(0.8f, 2.2f)
                var x = -7.5f
                while (x < left - 0.05f) { val w = min(r(1.4f, 2.6f), left - x); k.neonBlock(x + w / 2, 0f, z, w, hTop + r(-0.6f, 1.2f), d); x += w }
                x = right
                while (x < 7.45f) { val w = min(r(1.4f, 2.6f), 7.5f - x); k.neonBlock(x + w / 2, 0f, z, w, hTop + r(-0.6f, 1.2f), d); x += w }
                if (bot > 0.05f) k.neonBlock(gx, 0f, z, gw, bot, d)
                k.neonBlock(gx, top, z, gw, hTop - top, d)
                k.gap(left, bot, z - d / 2 - 0.3f, right, top, z + d / 2 + 0.3f, label, 2)
            }
            for (side in floatArrayOf(-1f, 1f)) if (rnd.nextFloat() < 0.8f) {
                k.neonBlock(side * r(10f, 16f), 0f, z + r(-4f, 4f), r(1.5f, 3f), r(2f, 9f), r(1.5f, 3f))
            }
        }
        // finish ring
        val fz = z0 - count * space
        k.neonRing(0f, 2.6f, fz, 2.2f)
        k.gap(-1.5f, 1.1f, fz - 0.4f, 1.5f, 4.1f, fz + 0.4f, "Finish · course clear", 2)
        return k.finish(Scenario.HOLO_GAPS, floatArrayOf(0f, 2.2f, 7f, 0f), HOLO, drone = "neo", thirdPersonDefault = true)
    }

    // ------------------------------------------------------------------ Holo Drift Chase (DJI Avata), from the GabrielFPV portfolio
    private fun holoDriftChase(): SceneData {
        val k = Kit(); val m = k.m
        val rnd = java.util.Random(5)
        val ctrl = listOf(
            0f to 0f, 38f to -6f, 62f to -34f, 52f to -66f, 20f to -70f, 4f to -48f, -14f to -40f,
            -46f to -62f, -70f to -40f, -62f to -4f, -30f to 10f,
        ).map { floatArrayOf(it.first, it.second) }
        val road = RoadSpline(ctrl, 1200)
        val n = road.samples; val step = road.length / n
        val rw = 11f
        m.ground(-200f, -220f, 200f, 160f, 0f, 0x020A06)
        k.neonGrid(-170f, -190f, 160f, 130f, 4f, 0x0C4A30)
        val p = FloatArray(4); val q = FloatArray(4)
        // signed curvature (+ = turning left), from the tangent change over 12 m
        fun curv(s: Float): Float {
            road.at(s - 6f, p); val ax = p[2]; val az = p[3]
            road.at(s + 6f, p); val bx = p[2]; val bz = p[3]
            return -(ax * bz - az * bx) / 12f
        }
        for (i in 0 until n) {
            road.at(i * step, p); road.at((i + 1) * step, q)
            val nx = -p[3]; val nz = p[2]; val nx2 = -q[3]; val nz2 = q[2]
            m.quad(p[0] - nx * rw / 2, 0.01f, p[1] - nz * rw / 2, p[0] + nx * rw / 2, 0.01f, p[1] + nz * rw / 2,
                q[0] + nx2 * rw / 2, 0.01f, q[1] + nz2 * rw / 2, q[0] - nx2 * rw / 2, 0.01f, q[1] - nz2 * rw / 2, 0x0A3A24, 0.35f)
            for (side in floatArrayOf(-1f, 1f)) {
                val o = side * rw / 2
                for ((b, w) in listOf(m to 0.07f, k.g to 0.45f)) {
                    b.quad(p[0] + nx * (o - w), 0.03f, p[1] + nz * (o - w), p[0] + nx * (o + w), 0.03f, p[1] + nz * (o + w),
                        q[0] + nx2 * (o + w), 0.03f, q[1] + nz2 * (o + w), q[0] - nx2 * (-o + w), 0.03f, q[1] - nz2 * (-o + w), NEON_G, 1f)
                }
            }
            // tyre walls on the outside of the bends
            if (i % 33 == 0) {
                val c = curv(i * step)
                if (abs(c) > 0.035f) {
                    val o = -Math.signum(c) * (rw / 2 + 1.6f)
                    k.neonBlock(p[0] + nx * o, 0f, p[1] + nz * o, 1.4f, 0.9f, 1.4f)
                }
            }
        }
        // towers around the course and the data wall ring
        for (i in 0 until 26) {
            val a = i / 26f * 2 * PIf; val rr = 95f + rnd.nextFloat() * 40f; val h = 4f + rnd.nextFloat() * 16f
            k.neonBlock(-4f + cos(a) * rr, 0f, -30f + sin(a) * rr, 4f + rnd.nextFloat() * 6f, h, 4f + rnd.nextFloat() * 6f)
        }
        for (i in 0 until 12) {
            val a = i / 12f * 2 * PIf
            k.dataWall(-4f + cos(a) * 175f, -30f + sin(a) * 175f, 90f - Math.toDegrees(a.toDouble()).toFloat(), 88f, 44f, 0f, 30 + i)
        }
        // overhead gantries to fly under (they count as gaps)
        for ((gi, f) in floatArrayOf(0.12f, 0.33f, 0.55f, 0.74f, 0.9f).withIndex()) {
            road.at(road.length * f, p)
            val nx = -p[3]; val nz = p[2]
            for (side in floatArrayOf(-1f, 1f)) k.neonBlock(p[0] + nx * side * 6.6f, 0f, p[1] + nz * side * 6.6f, 0.8f, 6.2f, 0.8f)
            val yawDeg = Math.toDegrees(atan2(-nz, nx).toDouble()).toFloat()
            m.at(p[0], 5.6f, p[1], yawDeg) { m.box(0f, 0f, 0f, 14f, 0.6f, 0.8f, NEON_FILL) }
            k.g.at(p[0], 5.55f, p[1], yawDeg) { k.g.box(0f, 0f, 0f, 14.2f, 0.7f, 1f, NEON_G, 1f) }
            val ex = abs(nx) * 7f + abs(nz) * 0.5f; val ez = abs(nz) * 7f + abs(nx) * 0.5f
            k.col(p[0] - ex, 5.6f, p[1] - ez, p[0] + ex, 6.2f, p[1] + ez)
            val axis = if (abs(p[2]) > abs(p[3])) 0 else 2
            val hx = if (axis == 0) 1.2f else 5.5f; val hz = if (axis == 0) 5.5f else 1.2f
            k.gap(p[0] - hx, 0f, p[1] - hz, p[0] + hx, 5.5f, p[1] + hz, "Gantry ${gi + 1}", axis)
        }
        // three neon cars drifting through the bends (slip angle grows with the bend, lead car sets the pace):
        // Mark's sports car leads, the Towner and the Hijet follow (box cars if the models are missing)
        val carBuild: LowPolyMeshBuilder.() -> Unit = {
            fun part(w: Float, h: Float, d: Float, x: Float, y: Float, z: Float) {
                box(x, y - h / 2, z, w, h, d, NEON_FILL)
                k.bars(this, w, h, d, x, y, z, 0.05f, NEON_G)
            }
            part(1.9f, 0.55f, 4.4f, 0f, 0.62f, 0f); part(1.55f, 0.5f, 2.1f, 0f, 1.13f, 0.3f); part(1.9f, 0.12f, 0.5f, 0f, 1.0f, 2.1f)
            for (x in floatArrayOf(-0.86f, 0.86f)) for (z in floatArrayOf(-1.4f, 1.35f)) prism(x, 0.05f, z, 0.33f, 0.58f, 8, 0x0A2A1C, emit = 0f)
            for (x in floatArrayOf(-0.7f, 0.7f)) box(x, 0.68f, 2.22f, 0.4f, 0.14f, 0.06f, 0xFF3355, emit = 1f)
            for (x in floatArrayOf(-0.6f, 0.6f)) box(x, 0.55f, -2.21f, 0.4f, 0.12f, 0.04f, 0xE8FFF4, emit = 1f)
        }
        val vmax = 25f; val vmin = 13f
        var s0 = 40f; var lastT = -1f
        val beta = FloatArray(3)
        val tmp = FloatArray(4)
        val cars = ArrayList<DynamicObject>()
        for (nCar in 0..2) {
            val model = CarModels.cars[CarModels.NAMES[nCar]]
            val half = model?.let { max(1.2f, it.length * 0.37f) } ?: 1.6f
            val tall = model?.height ?: 1.3f
            val move: (Float, Pose, Aabb?) -> Unit = { t, pose, col ->
                if (nCar == 0) {   // the lead car advances the shared pace once per frame
                    val dt = if (lastT < 0f) 0f else (t - lastT).coerceIn(0f, 0.1f)
                    lastT = t
                    val k0 = abs(curv(s0 + 6f))
                    s0 += (vmax - (vmax - vmin) * min(1f, k0 / 0.07f)) * dt
                }
                val s = s0 - nCar * 8.5f
                road.at(s, tmp)
                val want = (curv(s) * 11f).coerceIn(-0.75f, 0.75f)
                beta[nCar] += (want - beta[nCar]) * 0.06f
                val wide = -beta[nCar] * 1.6f + 0.6f * nCar * Math.signum(beta[nCar])
                pose.x = tmp[0] - tmp[3] * wide; pose.z = tmp[1] + tmp[2] * wide
                pose.yaw = Math.toDegrees((atan2(-tmp[2], -tmp[3]) + beta[nCar]).toDouble()).toFloat()
                col!!.set(pose.x - half, 0f, pose.z - half, pose.x + half, tall, pose.z + half)
            }
            if (model != null) {
                val (tris, lines) = CarModels.holo(model, NEON_FILL, NEON_G)
                k.dynamicMesh(tris, lines, animate = move)
            } else k.dynamic(collider = true, build = carBuild, animate = move)
            cars.add(k.dyn.last())
        }
        road.at(18f, p)
        return k.finish(Scenario.HOLO_CHASE, floatArrayOf(p[0], 2.6f, p[1], atan2(p[2], -p[3])), HOLO,
            drone = "avata", targets = cars, thirdPersonDefault = true)
    }
}

/** The drone a level starts with: the Neo for its holo gap run, the Avata everywhere else (same feel as before). */
val Scenario.defaultDrone get() = if (this == Scenario.HOLO_GAPS) DroneKind.NEO else DroneKind.AVATA
