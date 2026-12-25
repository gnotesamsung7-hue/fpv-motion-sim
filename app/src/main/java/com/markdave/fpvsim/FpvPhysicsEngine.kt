package com.markdave.fpvsim

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Axis-aligned box used for collisions and gap trigger zones. */
class Aabb(
    var minX: Float, var minY: Float, var minZ: Float,
    var maxX: Float, var maxY: Float, var maxZ: Float,
) {
    fun contains(x: Float, y: Float, z: Float) =
        x in minX..maxX && y in minY..maxY && z in minZ..maxZ

    fun set(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
        minX = x0; minY = y0; minZ = z0; maxX = x1; maxY = y1; maxZ = z1
    }

    fun center(axis: Int) = when (axis) { 0 -> (minX + maxX) / 2; 1 -> (minY + maxY) / 2; else -> (minZ + maxZ) / 2 }

    /** Axis along which the box is thinnest (the usual "fly-through" direction of a gap). */
    fun thinAxis(): Int {
        val dx = maxX - minX; val dy = maxY - minY; val dz = maxZ - minZ
        return if (dx <= dy && dx <= dz) 0 else if (dz <= dy) 2 else 1
    }

    companion object {
        /** Box standing on (cx, y, cz) with size sx * sy * sz. */
        fun of(cx: Float, y: Float, cz: Float, sx: Float, sy: Float, sz: Float) =
            Aabb(cx - sx / 2, y, cz - sz / 2, cx + sx / 2, y + sy, cz + sz / 2)
    }
}

/**
 * Surface radius of a big round body (the Death Star) on a latitude/longitude grid, from make_deathstar.py.
 * Row j = latitude -90 + j * step, column i = longitude i * step, longitude = atan2(z, x); values in decimetres.
 */
class RadiusMap(val cols: Int, val rows: Int, val step: Float, private val r: ShortArray, val latMin: Float = -90f) {
    val latMax get() = latMin + (rows - 1) * step
    val max: Float = r.maxOf { it.toInt() and 0xFFFF } / 10f
    private fun at(i: Int, j: Int) = (r[j.coerceIn(0, rows - 1) * cols + Math.floorMod(i, cols)].toInt() and 0xFFFF) / 10f

    /** Surface radius toward the unit direction (ux, uy, uz). */
    fun radius(ux: Float, uy: Float, uz: Float): Float {
        val lat = Math.toDegrees(asin(uy.coerceIn(-1f, 1f)).toDouble()).toFloat()
        var lon = Math.toDegrees(atan2(uz, ux).toDouble()).toFloat()
        if (lon < 0f) lon += 360f
        val fj = (lat - latMin) / step; val fi = lon / step
        val j = floor(fj).toInt(); val i = floor(fi).toInt(); val tj = fj - j; val ti = fi - i
        return (at(i, j) * (1 - ti) + at(i + 1, j) * ti) * (1 - tj) + (at(i, j + 1) * (1 - ti) + at(i + 1, j + 1) * ti) * tj
    }
}

/**
 * A round station centred at (cx, cy, cz), solid out to its surface (trench and dish included),
 * except inside [hole] (the tunnel, which has its own box walls). Only the outer [skin] metres push you out,
 * so the rooms deep inside are free.
 */
class StationShell(
    val cx: Float, val cy: Float, val cz: Float, val map: RadiusMap, val hole: Aabb, val skin: Float = 40f,
    val band: RadiusMap? = null,      // finer map of the trench band round the equator, used where it covers
) {
    private val n = FloatArray(3)
    private val bandSin = band?.let { sin(Math.toRadians((minOf(-it.latMin, it.latMax) - it.step).toDouble())).toFloat() } ?: -1f
    val max: Float = maxOf(map.max, band?.max ?: 0f)

    fun radius(ux: Float, uy: Float, uz: Float): Float =
        if (band != null && abs(uy) < bandSin) band.radius(ux, uy, uz) else map.radius(ux, uy, uz)

    /** Surface normal at direction u with surface radius rs (from the slope of the radius map). */
    fun normal(ux: Float, uy: Float, uz: Float, rs: Float): FloatArray {
        val h = sqrt(ux * ux + uz * uz)
        val ex: Float; val ez: Float
        if (h > 1e-4f) { ex = -uz / h; ez = ux / h } else { ex = 1f; ez = 0f }         // east
        val nx = -uy * ux / max(h, 1e-4f); val nz = -uy * uz / max(h, 1e-4f); val ny = h  // north
        val d = if (band != null && abs(uy) < bandSin) 0.0012f else 0.005f
        fun rAt(ax: Float, ay: Float, az: Float): Float { val l = sqrt(ax * ax + ay * ay + az * az); return radius(ax / l, ay / l, az / l) }
        val ge = (rAt(ux + ex * d, uy, uz + ez * d) - rs) / (d * rs)
        val gn = (rAt(ux + nx * d, uy + ny * d, uz + nz * d) - rs) / (d * rs)
        var ox = ux - ge * ex - gn * nx; var oy = uy - gn * ny; var oz = uz - ge * ez - gn * nz
        val l = sqrt(ox * ox + oy * oy + oz * oz); ox /= l; oy /= l; oz /= l
        n[0] = ox; n[1] = oy; n[2] = oz
        return n
    }
}

/** A gap the pilot should fly through. Cleared = entered and left out the other side without clipping. */
class GapZone(val box: Aabb, val label: String, val axis: Int = box.thinAxis()) {
    var inside = false
    var entrySide = 0f
    var clipsAtEntry = 0
}

enum class RateMode(
    val label: String,
    val maxSpeedKmh: Float,
    val smoothing: Float,   // input low-pass time constant (s)
    val response: Float,    // velocity response (1/s): lower = more inertia
    val yawGain: Float,     // deg/s of yaw per degree of wrist roll
    val climb: Float,       // m/s at full joystick
    val strafe: Float,      // m/s at full joystick
) {
    CINE("Cine", 25f, 0.35f, 1.0f, 0.9f, 1.5f, 2.0f),
    NORMAL("Normal", 55f, 0.15f, 1.8f, 1.5f, 3.0f, 4.0f),
    SPORT("Sport", 100f, 0.06f, 2.8f, 2.4f, 5.0f, 6.0f),
}

interface FlightEvents {
    fun onGapCleared(label: String)
    fun onGapMissed(label: String)
    fun onClip()
}

/**
 * DJI "point-to-fly" style kinematics:
 *  - wrist roll banks the camera and yaws the drone (more yaw with more speed)
 *  - wrist pitch sets the climb/dive angle of the flight direction
 *  - trigger pushes forward along the camera direction, with inertia and drag
 *  - mini joystick: altitude (Y) and sideways crab/strafe (X)
 */
/**
 * Uniform grid (16 m cells, on X/Z) over the boxes that never move, so a collision check looks only at the
 * boxes near the drone instead of all of them (Quezon City: 11,000+). Candidates come back in the list's own
 * order, so pushes are applied in exactly the same order as a full scan: same result, far less work.
 */
class ColliderGrid(val boxes: List<Aabb>, val count: Int) {
    private val cell = 16f
    private var x0 = 0f; private var z0 = 0f; private var nx = 1; private var nz = 1
    private var start = IntArray(1); private var items = IntArray(0)
    private var big = IntArray(0)                  // boxes too large for the grid: always checked
    private val mark = IntArray(count); private var stamp = 0
    var cand = IntArray(64); private set
    var n = 0; private set

    init {
        if (count > 0) {
            var a = Float.MAX_VALUE; var b = Float.MAX_VALUE; var c = -Float.MAX_VALUE; var d = -Float.MAX_VALUE
            for (i in 0 until count) { val o = boxes[i]; a = min(a, o.minX); b = min(b, o.minZ); c = max(c, o.maxX); d = max(d, o.maxZ) }
            x0 = a; z0 = b
            nx = ((c - a) / cell).toInt() + 1; nz = ((d - b) / cell).toInt() + 1
            val cnt = IntArray(nx * nz + 1); val bigL = ArrayList<Int>()
            fun span(o: Aabb, f: (Int) -> Unit) {
                val i0 = ((o.minX - x0) / cell).toInt().coerceIn(0, nx - 1); val i1 = ((o.maxX - x0) / cell).toInt().coerceIn(0, nx - 1)
                val k0 = ((o.minZ - z0) / cell).toInt().coerceIn(0, nz - 1); val k1 = ((o.maxZ - z0) / cell).toInt().coerceIn(0, nz - 1)
                for (k in k0..k1) for (i in i0..i1) f(k * nx + i)
            }
            fun isBig(o: Aabb) = ((o.maxX - o.minX) / cell + 1) * ((o.maxZ - o.minZ) / cell + 1) > 256
            for (j in 0 until count) { val o = boxes[j]; if (isBig(o)) bigL.add(j) else span(o) { cnt[it + 1]++ } }
            for (i in 1 until cnt.size) cnt[i] += cnt[i - 1]
            start = cnt.copyOf(); items = IntArray(cnt[cnt.size - 1]); val fill = cnt.copyOf()
            for (j in 0 until count) { val o = boxes[j]; if (!isBig(o)) span(o) { items[fill[it]++] = j } }   // j rising: each cell sorted
            big = bigL.toIntArray()
        }
    }

    /** Indices of static boxes whose cells touch the X/Z rectangle, in list order. */
    fun query(minX: Float, maxX: Float, minZ: Float, maxZ: Float) {
        n = 0
        if (count == 0) return
        if (++stamp == Int.MAX_VALUE) { mark.fill(0); stamp = 1 }
        fun add(j: Int) { if (mark[j] != stamp) { mark[j] = stamp; if (n == cand.size) cand = cand.copyOf(n * 2); cand[n++] = j } }
        val i0 = ((minX - x0) / cell).toInt(); val i1 = ((maxX - x0) / cell).toInt()
        val k0 = ((minZ - z0) / cell).toInt(); val k1 = ((maxZ - z0) / cell).toInt()
        if (i1 >= 0 && k1 >= 0 && i0 < nx && k0 < nz) {
            for (k in max(k0, 0)..min(k1, nz - 1)) for (i in max(i0, 0)..min(i1, nx - 1)) {
                val c = k * nx + i
                for (p in start[c] until start[c + 1]) add(items[p])
            }
        }
        for (j in big) add(j)
        java.util.Arrays.sort(cand, 0, n)
    }
}

class FpvPhysicsEngine {
    /** How many boxes at the start of the collider list never move (set from SceneData); -1 = check them all. */
    var staticColliders = -1
    private var grid: ColliderGrid? = null
    var x = 0f; var y = 1.5f; var z = 0f
    var yaw = 0f          // radians, + = turned right
    var camPitch = 0f     // radians
    var camRoll = 0f      // radians, + = banked right
    var vx = 0f; var vy = 0f; var vz = 0f
    var mode = RateMode.NORMAL
    var kind = DroneKind.AVATA      // which drone: its top speed, reaction and size
    val radius get() = kind.radius  // prop-guard hitbox
    var clipCount = 0
    var nearestObstacle = 99f
    var ceiling = 120f                  // most levels; open-sky levels raise it
    var shell: StationShell? = null     // the Death Star surface, when flying there
    /**
     * Station "down" (Death Star): when set, gives the up direction at a point (away from the station), and the
     * drone flies relative to it: turning is about that up, climb is along it, and the camera's horizon follows
     * the station, so a trench floor is always below you. Null = the normal world up (every other level).
     */
    var upAt: ((Float, Float, Float, FloatArray) -> Unit)? = null
    /**
     * Orbital physics in space (Death Star): gravity GM / r^2 toward (0, 0, 0), no air, the trigger is thrust.
     * It blends in between [orbitR0] and [orbitR1] from the centre; nearer the station the normal drone handling stays.
     * 0 = off (every other level).
     */
    var orbitGM = 0f; var orbitR0 = 0f; var orbitR1 = 0f; var orbitSurface = 0f
    var orbitBlend = 0f; private set        // 0 = drone handling, 1 = full orbital physics
    var periapsis = 0f; private set         // lowest and highest height above the surface on this orbit (m)
    var apoapsis = 0f; private set          // apoapsis < 0: escaping
    val up = floatArrayOf(0f, 1f, 0f)       // current up (station mode)
    val head = floatArrayOf(0f, 0f, -1f)    // current heading, level with up (station mode)
    private val tmp3 = FloatArray(3)

    private var sThr = 0f; private var sPitch = 0f; private var sRoll = 0f; private var sJx = 0f; private var sJy = 0f
    private var lastClipTime = -10f
    private var simTime = 0f

    fun reset(sx: Float, sy: Float, sz: Float, syaw: Float) {
        x = sx; y = sy; z = sz; yaw = syaw
        head[0] = sin(syaw); head[1] = 0f; head[2] = -cos(syaw)
        upAt?.let { f -> f(x, y, z, up); levelHead() }
        vx = 0f; vy = 0f; vz = 0f; camPitch = 0f; camRoll = 0f
        sThr = 0f; sPitch = 0f; sRoll = 0f; sJx = 0f; sJy = 0f
    }

    val speed get() = sqrt(vx * vx + vy * vy + vz * vz)

    /** Re-level the heading against the current up (keeps it pointing the same way as up turns). */
    private fun levelHead() {
        val d = head[0] * up[0] + head[1] * up[1] + head[2] * up[2]
        var hx = head[0] - d * up[0]; var hy = head[1] - d * up[1]; var hz = head[2] - d * up[2]
        val l = sqrt(hx * hx + hy * hy + hz * hz)
        if (l < 1e-3f) {   // heading lined up with up: pick any level direction
            val ax = if (abs(up[1]) < 0.9f) 0f else 1f; val ay = if (abs(up[1]) < 0.9f) 1f else 0f
            hx = ay * up[2]; hy = -ax * up[2]; hz = ax * up[1] - ay * up[0]
            val l2 = sqrt(hx * hx + hy * hy + hz * hz); hx /= l2; hy /= l2; hz /= l2
        } else { hx /= l; hy /= l; hz /= l }
        head[0] = hx; head[1] = hy; head[2] = hz
    }

    /** Right = heading x up. */
    fun right(out: FloatArray) {
        out[0] = head[1] * up[2] - head[2] * up[1]; out[1] = head[2] * up[0] - head[0] * up[2]; out[2] = head[0] * up[1] - head[1] * up[0]
    }

    fun forward(out: FloatArray) {
        if (upAt != null) {
            val c = cos(camPitch); val s = sin(camPitch)
            for (i in 0..2) out[i] = head[i] * c + up[i] * s
            return
        }
        val cp = cos(camPitch)
        out[0] = sin(yaw) * cp; out[1] = sin(camPitch); out[2] = -cos(yaw) * cp
    }

    private fun deadzone(v: Float, dz: Float) = if (abs(v) < dz) 0f else (v - dz * Math.signum(v)) / (1f - dz)

    fun step(
        dtIn: Float, throttle: Float, pitchDeg: Float, rollDeg: Float, joyX: Float, joyY: Float,
        colliders: List<Aabb>, gaps: List<GapZone>, events: FlightEvents, floorY: Float = 0f,
    ) {
        val dt = min(dtIn, 0.05f)
        simTime += dt
        val a = 1f - exp(-dt / mode.smoothing)
        sThr += (throttle - sThr) * a
        sPitch += (pitchDeg.coerceIn(-60f, 60f) - sPitch) * a
        sRoll += (rollDeg.coerceIn(-60f, 60f) - sRoll) * a
        sJx += (deadzone(joyX, 0.08f) - sJx) * a
        sJy += (deadzone(joyY, 0.08f) - sJy) * a

        val maxV = mode.maxSpeedKmh / 3.6f * kind.speedMul
        val roll = deadzone(sRoll / 60f, 0.04f) * 60f
        val speedFactor = 0.35f + 0.65f * min(speed / maxV, 1f)
        val turn = Math.toRadians((roll * mode.yawGain * speedFactor).toDouble()).toFloat() * dt
        val station = upAt
        val dvx: Float; val dvy: Float; val dvz: Float
        val f = FloatArray(3)
        val thrust = sThr * maxV
        if (station == null) {
            yaw += turn
            camPitch = Math.toRadians((deadzone(sPitch / 60f, 0.03f) * 60f * 0.9f).toDouble()).toFloat()
            camRoll = Math.toRadians((roll * 0.5f).toDouble()).toFloat()

            // Desired velocity: forward thrust + strafe + climb. First-order lag gives inertia and drag.
            forward(f)
            val rx = cos(yaw); val rz = sin(yaw)
            dvx = f[0] * thrust + rx * sJx * mode.strafe * kind.speedMul
            dvy = f[1] * thrust + sJy * mode.climb * kind.speedMul
            dvz = f[2] * thrust + rz * sJx * mode.strafe * kind.speedMul
        } else {
            // Station mode: up follows the station, so you can dive almost straight down (into the tunnel shaft).
            station(x, y, z, up); levelHead()
            val r = tmp3; right(r)
            val c = cos(turn); val s = sin(turn)
            for (i in 0..2) head[i] = head[i] * c + r[i] * s
            levelHead(); right(r)
            camPitch = Math.toRadians((deadzone(sPitch / 60f, 0.03f) * 60f * 1.5f).toDouble()).toFloat()
            camRoll = Math.toRadians((roll * 0.5f).toDouble()).toFloat()
            forward(f)
            yaw = atan2(head[0], -head[2])      // rough world heading for the co-op friend and the flight log
            val st = sJx * mode.strafe * kind.speedMul; val cl = sJy * mode.climb * kind.speedMul
            dvx = f[0] * thrust + r[0] * st + up[0] * cl
            dvy = f[1] * thrust + r[1] * st + up[1] * cl
            dvz = f[2] * thrust + r[2] * st + up[2] * cl
        }
        val k = 1f - exp(-dt * mode.response * kind.agility)
        val rr = sqrt(x * x + y * y + z * z)
        val w = if (orbitGM > 0f) ((rr - orbitR0) / (orbitR1 - orbitR0)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) } else 0f
        orbitBlend = w
        val kk = k * (1f - w)
        vx += (dvx - vx) * kk; vy += (dvy - vy) * kk; vz += (dvz - vz) * kk
        if (w > 0f) {
            // Space: thrust is an acceleration (no drag to cap your speed), gravity pulls toward the centre.
            val aMax = 3f * kind.speedMul; val aRcs = 1f * kind.speedMul      // gentle: a 2 s burn changes speed by 6 m/s (drone)
            val g = orbitGM / (rr * rr)
            val r = FloatArray(3); if (station != null) right(r) else { r[0] = cos(yaw); r[2] = sin(yaw) }
            val ux = if (station != null) up[0] else 0f; val uy = if (station != null) up[1] else 1f; val uz = if (station != null) up[2] else 0f
            vx += w * dt * (f[0] * sThr * aMax + r[0] * sJx * aRcs + ux * sJy * aRcs - g * x / rr)
            vy += w * dt * (f[1] * sThr * aMax + r[1] * sJx * aRcs + uy * sJy * aRcs - g * y / rr)
            vz += w * dt * (f[2] * sThr * aMax + r[2] * sJx * aRcs + uz * sJy * aRcs - g * z / rr)
        }
        if (orbitGM > 0f) orbitPoints(rr)

        // Move in small sub-steps so fast flight cannot tunnel through thin walls.
        val dist = speed * dt
        val steps = max(1, min(10, ceil(dist / (radius * 0.8f)).toInt()))
        val sdt = dt / steps
        val px = x; val py = y; val pz = z
        repeat(steps) {
            x += vx * sdt; y += vy * sdt; z += vz * sdt
            collide(colliders, events, floorY)
        }
        nearestObstacle = nearest(colliders)
        updateGaps(px, py, pz, gaps, events)
    }

    /** Autopilot: put the drone on its path (no collisions, no gate scoring); controls start fresh after. */
    fun follow(px: Float, py: Float, pz: Float, tx: Float, ty: Float, tz: Float, roll: Float, speed: Float) {
        x = px; y = py; z = pz; camRoll = roll
        val station = upAt
        if (station == null) {
            yaw += wrapPi(atan2(tx, -tz) - yaw)
            camPitch = asin(ty.coerceIn(-1f, 1f)).coerceIn(-1.3f, 1.3f)
        } else {
            station(x, y, z, up)
            val d = tx * up[0] + ty * up[1] + tz * up[2]
            camPitch = asin(d.coerceIn(-1f, 1f)).coerceIn(-1.55f, 1.55f)
            val hx = tx - d * up[0]; val hy = ty - d * up[1]; val hz = tz - d * up[2]
            val l = sqrt(hx * hx + hy * hy + hz * hz)
            if (l > 0.05f) { head[0] = hx / l; head[1] = hy / l; head[2] = hz / l }   // straight down the shaft: keep the old heading
            levelHead()
            yaw = atan2(head[0], -head[2])
        }
        vx = tx * speed; vy = ty * speed; vz = tz * speed
        sThr = 0f; sPitch = 0f; sRoll = 0f; sJx = 0f; sJy = 0f
        nearestObstacle = 99f
    }

    /** Periapsis and apoapsis heights from position and velocity (two-body orbit around the centre). */
    private fun orbitPoints(rr: Float) {
        val v2 = vx * vx + vy * vy + vz * vz
        val energy = v2 / 2f - orbitGM / rr
        val hx = y * vz - z * vy; val hy = z * vx - x * vz; val hz = x * vy - y * vx
        val h2 = hx * hx + hy * hy + hz * hz
        val e = sqrt(max(0f, 1f + 2f * energy * h2 / (orbitGM * orbitGM)))
        if (energy >= 0f) { periapsis = h2 / (orbitGM * (1f + e)) - orbitSurface; apoapsis = -1f; return }
        val a = -orbitGM / (2f * energy)
        periapsis = a * (1f - e) - orbitSurface; apoapsis = a * (1f + e) - orbitSurface
    }

    private fun wrapPi(a: Float): Float { var v = a; while (v > 3.1415927f) v -= 6.2831855f; while (v < -3.1415927f) v += 6.2831855f; return v }

    private fun clip(events: FlightEvents) {
        if (simTime - lastClipTime > 0.35f) {
            clipCount++
            lastClipTime = simTime
            events.onClip()
        }
    }

    private fun gridFor(colliders: List<Aabb>): ColliderGrid? {
        val sc = staticColliders
        if (sc < 0 || sc > colliders.size) return null
        val g = grid
        if (g != null && g.boxes === colliders && g.count == sc) return g
        return ColliderGrid(colliders, sc).also { grid = it }
    }

    private fun collide(colliders: List<Aabb>, events: FlightEvents, floorY: Float) {
        // Ground / water floor
        if (y < floorY + radius) {
            val hard = vy < -1.5f
            y = floorY + radius
            if (vy < 0) vy = -vy * 0.2f
            vx *= 0.9f; vz *= 0.9f
            if (hard) clip(events)
        }
        if (y > ceiling) { y = ceiling; if (vy > 0) vy = 0f }
        shell?.let { collideShell(it, events) }
        val g = gridFor(colliders)
        if (g == null) { for (b in colliders) pushOut(b, events); return }
        val m = radius + 1f            // margin: a push moves the drone at most a radius per box
        g.query(x - m, x + m, z - m, z + m)
        for (i in 0 until g.n) pushOut(colliders[g.cand[i]], events)
        for (i in g.count until colliders.size) pushOut(colliders[i], events)   // moving boxes (cars) come last, as in the list
    }

    private fun pushOut(b: Aabb, events: FlightEvents) {
        run {      // (body unchanged from the old per-box loop)
            if (x < b.minX - radius || x > b.maxX + radius || y < b.minY - radius || y > b.maxY + radius ||
                z < b.minZ - radius || z > b.maxZ + radius) return
            val cx = x.coerceIn(b.minX, b.maxX); val cy = y.coerceIn(b.minY, b.maxY); val cz = z.coerceIn(b.minZ, b.maxZ)
            var nx = x - cx; var ny = y - cy; var nz = z - cz
            val d = sqrt(nx * nx + ny * ny + nz * nz)
            if (d >= radius) return
            var push: Float
            if (d > 1e-5f) {
                nx /= d; ny /= d; nz /= d; push = radius - d
            } else {
                // Center inside the box: push out along the shallowest face.
                val opts = floatArrayOf(x - b.minX, b.maxX - x, y - b.minY, b.maxY - y, z - b.minZ, b.maxZ - z)
                var best = 0
                for (i in 1 until 6) if (opts[i] < opts[best]) best = i
                nx = 0f; ny = 0f; nz = 0f
                when (best) { 0 -> nx = -1f; 1 -> nx = 1f; 2 -> ny = -1f; 3 -> ny = 1f; 4 -> nz = -1f; else -> nz = 1f }
                push = opts[best] + radius
            }
            x += nx * push; y += ny * push; z += nz * push
            // Gentle prop-guard bounce: reflect the normal part, damp the rest.
            val vn = vx * nx + vy * ny + vz * nz
            if (vn < 0) {
                vx -= 1.3f * vn * nx; vy -= 1.3f * vn * ny; vz -= 1.3f * vn * nz
                vx *= 0.7f; vy *= 0.7f; vz *= 0.7f
                clip(events)
            }
        }
    }

    private fun collideShell(s: StationShell, events: FlightEvents) {
        val dx = x - s.cx; val dy = y - s.cy; val dz = z - s.cz
        val d = sqrt(dx * dx + dy * dy + dz * dz)
        if (d > s.max + radius || d < 1f || s.hole.contains(x, y, z)) return
        val ux = dx / d; val uy = dy / d; val uz = dz / d
        val rs = s.radius(ux, uy, uz)
        val pen = rs + radius - d
        if (pen <= 0f || pen > s.skin) return
        val n = s.normal(ux, uy, uz, rs)
        val push = pen * max(n[0] * ux + n[1] * uy + n[2] * uz, 0.2f)   // a wall leans: push less than the radial depth
        x += n[0] * push; y += n[1] * push; z += n[2] * push
        val vn = vx * n[0] + vy * n[1] + vz * n[2]
        if (vn < 0) {
            vx -= 1.3f * vn * n[0]; vy -= 1.3f * vn * n[1]; vz -= 1.3f * vn * n[2]
            vx *= 0.7f; vy *= 0.7f; vz *= 0.7f
            clip(events)
        }
    }

    private fun nearest(colliders: List<Aabb>): Float {
        var best = 99f
        shell?.let { s ->
            val dx = x - s.cx; val dy = y - s.cy; val dz = z - s.cz
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            if (d > 1f && d < s.max + 99f && !s.hole.contains(x, y, z)) {
                val gap = d - s.radius(dx / d, dy / d, dz / d) - radius
                if (gap > -s.skin) best = min(best, max(gap, 0f))
            }
        }
        fun test(b: Aabb) {
            val dx = max(max(b.minX - x, 0f), x - b.maxX)
            val dy = max(max(b.minY - y, 0f), y - b.maxY)
            val dz = max(max(b.minZ - z, 0f), z - b.maxZ)
            val lim = best + radius        // (was `best`: skipped boxes up to a radius too early, so the answer depended on list order)
            if (dx > lim || dy > lim || dz > lim) return
            val d = sqrt(dx * dx + dy * dy + dz * dz) - radius
            if (d < best) best = d
        }
        val g = gridFor(colliders)
        if (g == null) { for (b in colliders) test(b); return max(best, 0f) }
        // Grow the search square until it surely holds the nearest box (any box closer than R lies inside it).
        var r = 8f
        while (true) {
            g.query(x - r, x + r, z - r, z + r)
            for (i in 0 until g.n) test(colliders[g.cand[i]])
            if (best + radius <= r || r > 99f + radius) break
            r *= 2f
        }
        for (i in g.count until colliders.size) test(colliders[i])
        return max(best, 0f)
    }

    private fun axisVal(axis: Int, ax: Float, ay: Float, az: Float) = when (axis) { 0 -> ax; 1 -> ay; else -> az }

    private fun updateGaps(px: Float, py: Float, pz: Float, gaps: List<GapZone>, events: FlightEvents) {
        for (g in gaps) {
            val inNow = g.box.contains(x, y, z)
            if (inNow && !g.inside) {
                g.inside = true
                g.clipsAtEntry = clipCount
                g.entrySide = Math.signum(axisVal(g.axis, px, py, pz) - g.box.center(g.axis))
            } else if (!inNow && g.inside) {
                g.inside = false
                val exitSide = Math.signum(axisVal(g.axis, x, y, z) - g.box.center(g.axis))
                if (exitSide != 0f && exitSide != g.entrySide) {
                    if (clipCount == g.clipsAtEntry) events.onGapCleared(g.label) else events.onGapMissed(g.label)
                }
            }
        }
    }
}
